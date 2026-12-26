// Only the host's public text projection is eligible. A group may contain
// several questions, even with reused tool-call IDs. Match the whole occurrence.
const boundary = new Set(["tool-quiz","tool-probe","tool-recall","tool-ask_user_question","tool-explain","tool-problem"]);

function replyParts(view,review) {
  const messages=view.transcript || [];
  const o=review.occurrence;
  if (review.practice) {
    // Practice answers create learner markers, rather than tool results.
    const i=messages.findIndex(m=>m.role==="user" && !review.before.has(m.id) &&
      m.parts.some(p=>review.problemId ?
        p.type==="data-plugin-problem-submission" && p.data?.problemId===review.problemId :
        p.type==="data-practice-thinking" && p.data?.problemCallId===o.toolCallId));
    if (i<0 || messages[i+1]?.role!=="assistant") return;
    return {parts:messages[i+1].parts};
  }
  for (const message of messages) {
    if (message.role!=="assistant") continue;
    const i=message.parts.findIndex(p=>p.type==="tool-"+o.toolName && p.toolCallId===o.toolCallId &&
      p.sourceMessageId===o.messageId && p.sourceContentIndex===o.contentIndex && p.state==="output-available");
    if (i<0) continue;
    // Ignore any text the teacher wrote while posing the original question.
    const answer=message.parts[i].output;
    // Only the public verdict on a finished quiz. Never send the answer key,
    // the private reasoning, or a collapsed "Why" explanation.
    const verdict=answer?.kind==="quiz" && typeof answer.correct==="boolean" && !answer.dontKnow ?
      answer.correct?"回答正确":"回答有误" : "";
    const start=message.parts.findIndex((p,j)=>j>i && p.type==="step-start");
    const parts=start<0 ? [] : message.parts.slice(start);
    // A delivered interactive artifact is rendered as a synthetic user row.
    // Continue ONLY across these rows, never a learner message or another quiz.
    for (let j=messages.indexOf(message)+1;j<messages.length;j++) {
      const row=messages[j];
      if (row.role!=="user") break;
      const [first,second]=row.parts;
      const marker=row.parts.length===1 ? first :
        row.parts.length===2 && row.metadata?.subagentResult && first.type==="text" ? second : undefined;
      if (marker?.type!=="data-subagent-artifact") break;
      if (messages[j+1]?.role==="assistant") parts.push(...messages[++j].parts);
    }
    return {parts,verdict};
  }
}

export function selectedLetters(page,input) {
  const values=page.layout?.values;
  const answer=input?.type==="answer" && input.answer;
  if(!values || !answer || answer.dontKnow || answer.other || !answer.values?.length)return;
  const picked=answer.values.map(v=>values.indexOf(v));
  if(picked.some(i=>i<0 || i>25))return;
  return picked.sort((a,b)=>a-b).map(i=>String.fromCharCode(65+i)).join("、");
}

export function startReview(page,context,input) {
  const practice=!!context.problem;
  return {page,practice,selected:selectedLetters(page,input),occurrence:(context.question||context.problem).occurrence,
    problemId:context.problem?.problemId,
    before:practice ? new Set(context.messages.map(m=>m.id)) : undefined,
    id:crypto.randomUUID(),text:"",phase:"waiting"};
}

export function reviewBody(view,review) {
  const matched=replyParts(view,review);
  if (matched) {
    const text=[];
    for (const part of matched.parts) {
      if (boundary.has(part.type) || part.pluginQuestion || part.pluginProblem) break;
      if (part.type==="text" && typeof part.text==="string" && part.text.trim()) text.push(part.text);
    }
    const body=[matched.verdict && "**"+matched.verdict+"**",...text].filter(Boolean).join("\n\n").trim();
    if (body) return body.length>48000 ? body.slice(0,47960)+"\n\n（长回复余下部分请在电脑查看）" : body;
  }
}

export function updateReview(review,view,page) {
  const body=reviewBody(view,review);
  if(body) review.text=body;
  const next=page && page.identity!==review.page.identity ? page.identity : undefined;
  if (review.next!==next) {
    review.next=next;
    review.ticket=next ? crypto.randomUUID() : undefined;
  }
  review.phase=view.status==="error" ? "error" :
    next ? "done" : view.busy || view.status==="streaming" || view.status==="submitted" ?
      (review.text ? "streaming" : "waiting") : "done";
}

export function feedbackPacket(review) {
  if (!review) return;
  const {id,text,phase,ticket}=review;
  // Send full snapshots on change, not append-only deltas. A resumed or
  // restarted tablet that lacks the acknowledged revision will request it again.
  if (review.body!==text) {
    review.body=text;
    review.revision=crypto.randomUUID();
  }
  return {id,phase,revision:review.revision,...(ticket ? {next:ticket} : {}),
    ...(review.selected ? {selected:review.selected} : {}),
    ...(ticket && review.action?.practice ? {practice:true} : {}),
    ...(review.ack===review.revision ? {} : {text})};
}

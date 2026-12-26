// Only the host's public text projection is eligible. A group may contain
// several questions, even with reused tool-call IDs. Match the whole occurrence.
const boundary = new Set(["tool-quiz","tool-probe","tool-recall","tool-ask_user_question","tool-explain","tool-problem"]);

function replyParts(view,review) {
  const messages=view.transcript;
  const o=review.occurrence;
  if (review.practice) {
    // Practice answers create learner markers, rather than tool results.
    const i=messages.findIndex(m=>m.role==="user" && !review.before.has(m.id) &&
      m.parts.some(p=>review.problemId ?
        p.type==="data-plugin-problem-submission" && p.data?.problemId===review.problemId :
        p.type==="data-practice-thinking" && p.data?.problemCallId===o.toolCallId));
    if (i<0 || messages[i+1]?.role!=="assistant") return;
    return messages[i+1].parts;
  }
  for (const message of messages) {
    if (message.role!=="assistant") continue;
    const i=message.parts.findIndex(p=>p.type==="tool-"+o.toolName && p.toolCallId===o.toolCallId &&
      p.sourceMessageId===o.messageId && p.sourceContentIndex===o.contentIndex && p.state==="output-available");
    if (i<0) continue;
    // Ignore any text the teacher wrote while posing the original question.
    const start=message.parts.findIndex((p,j)=>j>i && p.type==="step-start");
    return start<0 ? undefined : message.parts.slice(start);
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

export function updateReview(review,view,page) {
  const parts=replyParts(view,review);
  if (parts) {
    const text=[];
    for (const part of parts) {
      if (boundary.has(part.type) || part.pluginQuestion || part.pluginProblem) break;
      if (part.type==="text" && typeof part.text==="string" && part.text.trim()) text.push(part.text);
    }
    const body=text.join("\n\n").trim();
    if (body) review.text=body.length>48000 ? body.slice(0,47960)+"\n\n（长回复余下部分请在电脑查看）" : body;
  }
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

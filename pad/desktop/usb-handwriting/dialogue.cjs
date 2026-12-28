const { instructions } = require("./tutor.cjs");

// Conservative estimate for CJK and maths. Never trim half a turn or detach a crop.
const tokens=text=>Math.ceil((text.match(/[\x00-\x7f]/g)?.length||0)*0.45+
  text.replace(/[\x00-\x7f]/g,"").length*1.55)+12;
const textBlock=text=>({type:"text",text});
const usage={input:0,output:0,cacheRead:0,cacheWrite:0,totalTokens:0,
  cost:{input:0,output:0,cacheRead:0,cacheWrite:0,total:0}};

function pairs(list,limit=96000) {
  if (!Array.isArray(list)) return [];
  const out=[];
  for(let i=list.length-1;i>=0 && limit>0;i--) {
    const p=list[i];
    if (typeof p?.question!=="string" || typeof p.answer!=="string" ||
      !p.question.trim() || !p.answer.trim() || p.question.length>1000 || p.answer.length>24000) break;
    limit-=p.question.length+p.answer.length+24;
    if(limit<0)break;
    out.push({question:p.question,answer:p.answer});
  }
  return out.reverse();
}
function dialogue({model,cap,prompt,refs,question,history,legacy,preferences,student,submitted,reference,policy="",usageKind="side"}) {
  const focus=refs.map(b=>b.text||"").join("\n");
  const systemPrompt=[instructions(preferences,usageKind,question,focus),policy].filter(Boolean).join("\n");
  const window=cap?.contextWindow>0 ? cap.contextWindow : 32768;
  const blocks=[textBlock("题目：\n"+prompt),...refs];
  if(student) blocks.push(textBlock((submitted?"学生已提交的作答":"学生当前作答（可能尚未提交）")+"\n"+student));
  if(reference)blocks.push(textBlock("本题参考答案，需独立核对，与学生作答分开看\n"+reference));
  const ask=q=>textBlock("追问："+q);
  let remaining=window-Math.min(8192,Math.ceil(window*0.25))-tokens(systemPrompt)-tokens(question)-128;
  for(const b of blocks) remaining-=b.type==="image" ? 1800 : tokens(b.text);
  if(remaining<0) throw Error("capacity");
  const kept=[];
  for (let i=history.length-1;i>=0;i--) {
    const pair=history[i];
    const cost=tokens(pair.question)+tokens(pair.answer)+32;
    if(cost>remaining)break;
    kept.unshift(pair);
    remaining-=cost;
  }
  if(legacy && tokens(legacy)+45<=remaining)
    blocks.push(textBlock("旧版记录，仅作背景，发言者不确定\n"+legacy));
  if(kept.length<history.length)blocks.push(textBlock("更早的对话未带入，如指代不清请确认。"));
  const messages=[];
  const now=Date.now()-kept.length*2;
  const user=q=>messages.push({role:"user",timestamp:now+messages.length,
    content:messages.length ? [ask(q)] : [...blocks,ask(q)]});
  for(const turn of kept) {
    user(turn.question);
    messages.push({role:"assistant",content:[textBlock(turn.answer)],provider:model.provider,
      model:model.id,api:cap?.api || (model.provider==="chatgpt"?"openai-responses":"openai-completions"),
      timestamp:now+messages.length,stopReason:"stop",usage:{...usage}});
  }
  user(question);
  return {systemPrompt,messages};
}

module.exports={dialogue,pairs,tokens};

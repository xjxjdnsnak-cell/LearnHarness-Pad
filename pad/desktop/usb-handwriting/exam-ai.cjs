const {modelFor,capabilities,instructions}=require("./tutor.cjs");
const {tokens,dialogue}=require("./dialogue.cjs");
const {analysisPrompt,analysisBlocks,readAnalysis}=require("./exam-analysis.cjs");
const {generationPrompt,selectReference,cardFor,verifyCandidate}=require("./exam-plan.cjs");

function parseObject(text) {
  const json=text.trim().replace(/^```(?:json)?\s*/i,"").replace(/\s*```$/,"");
  try {
    const obj=JSON.parse(json);
    if(obj && !Array.isArray(obj) && typeof obj==="object")return obj;
  } catch {}
  throw Error("模型未返回完整结构，未采用这次结果");
}
const text=s=>({type:"text",text:s});
const user=content=>({role:"user",timestamp:Date.now(),content});
const visible=m=>m?.content?.filter(b=>b.type==="text").map(b=>b.text).join("")||"";
const feedbackRule=`你正在讲评一道已经交卷的考试变式。对照题目独立核验给出的参考解，检验学生采用的方法。选择题选项以实际提交为准。手写图的淡色作废步骤仅作背景，草稿不是另一份最终答案。数值错误和方法错误要区分。只有结果、无法辨认、参考解不成立或证据冲突时如实说明。若有错，先帮他跨过具体那一步，再讲有必要的依据。不要把辅助提示算成考试成功。
首行只输出判定标识 [correct]、[incorrect]、[partial] 或 [unknown]，换行后给学生可见的中文讲解。不得输出内部元数据。`;
function splitVerdict(raw) {
  const first=raw.indexOf("\n");
  if(first<0)return;
  const verdict=/^\[(correct|incorrect|partial|unknown)\]$/.exec(raw.slice(0,first).trim());
  return {outcome:verdict?.[1]||"unknown",text:(verdict?raw.slice(first+1):raw).trim()};
}
function verdict(question) {
  if(!question.options.length)return null;
  return question.selected.length===question.correct.length &&
    question.correct.every(i=>question.selected.includes(i))?"correct":"incorrect";
}

class ExamAI {
  constructor(ctx,tutor) { this.ctx=ctx; this.tutor=tutor; }

  async ask(context,abort,progress) {
    let model,cap;
    try { model=await modelFor(this.ctx);cap=await capabilities(this.ctx,model); }
    catch { throw Error("请检查电脑教学模型及登录状态"); }
    const parts=context.messages.flatMap(m=>m.content);
    const cost=parts.reduce((sum,p)=>sum+(p.type==="image"?2000:tokens(p.text)),tokens(context.systemPrompt));
    // piEngineForSpec permits images on custom endpoints even when their
    // discovery document only declares text. Let that transport decide.
    if(model.provider!=="custom" && cap?.input && !cap.input.includes("image") && parts.some(b=>b.type==="image"))
      throw Error("当前教学模型不支持图片，未更换模型。请改用文字或选择能看图的模型");
    if(cap?.contextWindow && cost>cap.contextWindow*.8)throw Error("超过所选模型容量，请减少资料范围");
    const signal=AbortSignal.any([abort,AbortSignal.timeout(240000),...(this.ctx.signal?[this.ctx.signal]:[])]);
    signal.throwIfAborted();
    const req={model,purpose:"user",context,signal,options:{maxRetries:0}};
    let raw="",final;
    try {
      if(progress) {
        for await(const event of this.ctx.inference.stream(req)) {
          signal.throwIfAborted();
          if(event.type==="text_delta") {
            raw+=event.delta;
            if(raw.length>32000)throw Error("size");
            progress(raw);
          } else if(event.type==="done"){final=event.message;break;}
          else if(event.type==="error")throw Error("stream");
        }
      } else final=await this.ctx.inference.complete(req);
    } catch {throw Error("教学模型未完成请求，请检查连接、模型和额度。不会自动重发");}
    signal.throwIfAborted();
    const body=visible(final).trim();
    if(final?.stopReason!=="stop" || !body || body.length>(progress?32000:150000))
      throw Error("模型输出不完整，未当作成功记录。请缩小范围后重试");
    return body;
  }
  async analyze(role,chunk,signal) {
    const body=await this.ask({systemPrompt:analysisPrompt,messages:[user(analysisBlocks(role,chunk))]},signal);
    return readAnalysis(chunk,parseObject(body),role);
  }
  async generate(sources,session,signal) {
    const ref=selectReference(sources,session);
    const card=cardFor(ref,sources,session);
    let error="";
    for(let i=0;i<2;i++) {
      const request={card,...(error ? {repair:error}: {})};
      const body=await this.ask({systemPrompt:generationPrompt,messages:[user([text(JSON.stringify(request))])]},signal);
      const prefix="变式未通过检查。";
      let value;
      try {
        value=parseObject(body);
        if(value.reject)throw Error("本题无法在给定范围内完成");
        return verifyCandidate(value,ref,session);
      } catch(e) {
        if(value?.reject)throw Error("这道依据与所选范围或要求不匹配，请调整章节或更换依据");
        error=e.message;
        if(i===1)throw Error(prefix+error+"。本次已停止，请换一份依据或调整要求");
      }
    }
  }
  async grade(q,png,signal,onText) {
    const result=verdict(q);
    const data={题目:q.prompt,学生提交:q.submitted,手写分区:q.roles,把握度:q.confidence,
      已核对选项:result,参考结论:q.answer,评分依据:q.solution};
    const blocks=[text(JSON.stringify(data))];
    if(png)blocks.push(text("本次提交的手写原稿"),{type:"image",mimeType:"image/png",data:png});
    const systemPrompt=instructions(this.tutor.preferences,"grade",q.submitted,q.stem)+"\n"+feedbackRule;
    const body=await this.ask({systemPrompt,messages:[user(blocks)]},signal,raw=>{
      const reply=splitVerdict(raw);
      if(reply?.text)onText(reply.text);
    });
    const reply=splitVerdict(body) || {outcome:"unknown",text:body};
    if(!reply.text || /^\[[a-z]+\]$/.test(reply.text))throw Error("本次讲解不完整");
    if(result && reply.outcome!=="unknown" && reply.outcome!==result) {
      return {outcome:"unknown",text:"选项核对与讲评不一致，本题暂不计入掌握情况。请在本课记录核对，或继续追问。"};
    }
    return reply;
  }
  async discuss(q,question,signal,onText) {
    const model=await modelFor(this.ctx);
    const cap=await capabilities(this.ctx,model);
    const context=dialogue({model,cap,prompt:q.prompt,history:q.dialogue||[],question,usageKind:"exam",
      student:q.submitted||q.written,submitted:!!q.submitted,reference:q.explanation?q.answer:undefined,
      preferences:this.tutor.preferences,refs:q.explanation?[text("本题已给出的讲解\n"+q.explanation)]:[],
      policy:q.submitted?"沿着本题讲评继续。":"这题尚未提交，只给思路线索，不提前说答案。"});
    return this.ask(context,signal,onText);
  }
}
module.exports={ExamAI,parseObject,feedbackRule,splitVerdict};

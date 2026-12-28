const { randomUUID } = require("node:crypto");
const { modelFor, capabilities } = require("./tutor.cjs");
const { dialogue, pairs } = require("./dialogue.cjs");

const uuid = /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/;
const active = turn => turn && ["upload","waiting","streaming"].includes(turn.phase);

function parseImages(list) {
  if (!Array.isArray(list) || list.length<2 || list.length>9) throw new Error("count");
  return list.map(item => {
    if (typeof item!=="string" || item.length>800000 || !/^[a-zA-Z0-9+/]+={0,2}$/.test(item))
      throw new Error("image");
    const mimeType = item.startsWith("iVBORw0KGgo") ? "image/png" : item.startsWith("/9j/") ? "image/jpeg" : null;
    if (!mimeType) throw new Error("format");
    return {type:"image",mimeType,data:item};
  });
}

function references(data,kind) {
  const payload=JSON.parse(data);
  if (kind==="quotes" || kind==="mixed") {
    const mixed=kind==="mixed";
    const quotes=mixed ? payload.items : payload;
    if (!Array.isArray(quotes) || !quotes.length || quotes.length>8) throw new Error("count");
    const blocks=[];
    const images=mixed ? parseImages(payload.images) : [];
    let crop=1;
    if (mixed) {
      const n=quotes.filter(ref=>ref.from==="ink").length;
      if (n===quotes.length || n+1!==images.length) throw new Error("crop count");
      blocks.push({type:"text",text:"草稿上下文图（圈框编号对应下方引用，淡色为作废笔迹）"},images[0]);
    }
    quotes.forEach(({from,text},i)=>{
      if (mixed && from==="ink" && text===undefined) {
        blocks.push({type:"text",text:"引用 "+(i+1)+"（手写草稿局部）"},images[crop++]);
        return;
      }
      if (!["prompt","feedback"].includes(from) || typeof text!=="string" || !text.trim() || text.length>3000)
        throw new Error("excerpt");
      blocks.push({type:"text",text:"引用 "+(i+1)+"（"+(from==="prompt" ? "题干" : "本题 AI 反馈")+"）\n"+text});
    });
    return blocks;
  }
  return parseImages(payload).flatMap((image,i)=>[
    {type:"text",text:i ? "局部 "+i : "上下文图（编号与局部一一对应，编号圈框仅为提问标记，淡色作废笔迹不是答案）"},image
  ]);
}

// One memory-only conversation for the current link, question and frozen selection.
// No images in frontend RPC results, chat records, model tools or submission files.
class PictureAsk {
  constructor(ctx,tutor,exam) { this.ctx=ctx; this.tutor=tutor; this.exam=exam; }

  clear() {
    clearTimeout(this.expiry);
    this.expiry=null;
    this.turn?.controller.abort();
    this.turn=null;
    this.scope=null;
    this.references=null;
    this.history=[];
    this.legacy="";
    this.used=new Set();
    this.token=randomUUID();
  }

  offer(message) {
    if (!this.ctx.inference || message.op!=="sync") return;
    const scope=JSON.stringify([message.owner,message.key,message.figureId,message.prompt]);
    if (scope!==this.scope) {
      this.clear();
      this.scope=scope;
      this.owner=message.owner;
    }
    const t=this.turn;
    this.student=message.feedback?.selected || message.writing?.text ||
      message.choices?.selected?.map(i=>String.fromCharCode(65+i)).join("、") || "";
    this.page=message.key;
    const capabilities={token:this.token,quotes:true,mixed:true,dialogue:true};
    if (!t) return capabilities;
    return {...capabilities,id:t.id,phase:t.phase,offset:t.offset,error:t.error,
      ...(t.seen===t.text.length && t.seenPhase===t.phase ? {} : {text:t.text})};
  }

  receive(packet, identity, prompt) {
    let t=this.turn;
    if (!packet) {
      if (t) this.clear();
      return false;
    }
    if (packet.token!==this.token || !uuid.test(packet.id)) return false;
    // A killed desktop view cannot leave an unbounded image cache behind.
    if (this.expiry) this.expiry.refresh();
    else this.expiry=setTimeout(()=>this.clear(),300000).unref();
    if (packet.stop) {
      if (t?.id===packet.id && active(t)) {
        t.controller.abort();
        t.phase="stopped";
        t.buffer="";
      }
      return false;
    }
    if (packet.id!==t?.id) {
      if (this.used.has(packet.id) || active(t) || !uuid.test(packet.group) ||
          typeof packet.question!=="string" || !packet.question.trim() || packet.question.length>1000) return false;
      this.used.add(packet.id);
      const kind=packet.kind ?? "images";
      if (!["quotes","images","mixed"].includes(kind)) return false;
      const reuse=t?.group===packet.group && t.kind===kind && this.references;
      if (!reuse) {
        this.references=null;
        this.history=packet.page===this.page ? pairs(packet.thread,48000) : [];
        this.legacy=(!packet.page || packet.page===this.page) && typeof packet.context==="string" ? packet.context.slice(-16000) : "";
      }
      t=this.turn={id:packet.id,group:packet.group,question:packet.question,controller:new AbortController(),
        kind,student:this.student,phase:"upload",offset:0,buffer:"",text:"",total:packet.total};
      if (reuse) {
        this.run(t,identity,prompt);
        return true;
      }
    }
    t.seen=packet.seen;
    t.seenPhase=packet.seenPhase;
    if (t.phase!=="upload" || packet.offset!==t.offset) return active(t);
    if (!Number.isInteger(t.total) || t.total<1 || t.total>(t.kind==="quotes" ? 150000 : 7200100) ||
        typeof packet.chunk!=="string" || !packet.chunk.length || packet.chunk.length>110000 ||
        t.offset+packet.chunk.length>t.total) {
      t.phase="error"; t.error="引用不完整，请重新圈选"; return false;
    }
    t.buffer+=packet.chunk;
    t.offset+=packet.chunk.length;
    if (t.offset===t.total) {
      try { this.references=references(t.buffer,t.kind); }
      catch { t.phase="error"; t.error="引用格式异常，请重新圈选"; }
      t.buffer="";
      if (this.references) this.run(t,identity,prompt);
    }
    return active(t);
  }

  async run(t,identity,prompt) {
    t.phase="waiting";
    const signal=t.controller.signal;
    const timer=setTimeout(()=>t.controller.abort(),180000);
    let error="请在电脑上检查本题的模型设置";
    try {
      const [session]=JSON.parse(identity);
      const exam=this.exam?.(session,identity);
      const chat=exam || this.ctx.learning.getSession(session);
      if (!chat) throw new Error("session");
      const model=await modelFor(this.ctx,chat,"sideQuestion");
      const cap=await capabilities(this.ctx,model);
      signal.throwIfAborted();
      error="题目与圈选超过所选模型容量，请缩小选区";
      const context=dialogue({model,cap,prompt,question:t.question,refs:this.references,
        history:this.history,legacy:this.legacy,preferences:this.tutor?.preferences,
        student:exam?.submitted||t.student,submitted:!!exam?.submitted,reference:exam?.reference,policy:exam?.policy});
      error=t.kind==="quotes" ? "未能完成追问，请检查电脑网络和模型额度" :
        "未能完成图片追问，请检查电脑模型的图片支持、网络和额度";
      const stream=this.ctx.inference.stream({model,purpose:"user",signal,options:{maxRetries:0},
        context});
      for await (const event of stream) {
        signal.throwIfAborted();
        if (event.type==="text_delta") {
          t.text+=event.delta;
          if (t.text.length>24000) { t.text=t.text.slice(0,24000); error="回答太长，请缩小问题范围"; throw new Error("size"); }
          t.phase="streaming";
        }
        if (event.type==="error") throw new Error("model");
        if (event.type!=="done") continue;
        const msg=event.message;
        const body=msg.content.filter(b=>b.type==="text").map(b=>b.text).join("");
        if (msg.stopReason!=="stop" || !body.trim() || body.length>24000) throw new Error("incomplete");
        t.text=body;
        t.phase="done";
        this.history=pairs([...this.history,{question:t.question,answer:body}]);
        exam?.markHelp?.();
        return;
      }
      throw new Error("incomplete");
    } catch {
      if (t.phase!=="stopped") {
        t.phase="error";
        t.error=signal.aborted ? "追问超时或已中断" : error;
      }
    } finally { clearTimeout(timer); }
  }
}

module.exports={ PictureAsk };

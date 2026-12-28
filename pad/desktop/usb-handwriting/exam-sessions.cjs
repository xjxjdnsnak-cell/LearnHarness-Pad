const fs=require("node:fs");
const path=require("node:path");
const {randomUUID}=require("node:crypto");
const {atomic,read}=require("./exam-papers.cjs");
const {priorityFor,blueprint,references}=require("./exam-plan.cjs");
const {hash}=require("./course-index.cjs");
const {pairs}=require("./dialogue.cjs");

const examId=id=>typeof id==="string" && /^exam_[0-9a-f-]{36}$/.test(id);
const keyOf=q=>hash(q.identity);
const feedback=(q,phase,text,next)=>({id:q.feedback?.id||randomUUID(),revision:randomUUID(),phase,text,next,
  ...(q.options.length?{selected:q.submitted}:{})});
const labelOf=i=>String.fromCharCode(65+i);
function buildQuestion(generated,s) {
  const num=s.history.length+1;
  const label=generated.meta.route==="style"?"依卷风格命题":({paper:"真题变式",mock:"模拟卷变式",
    teacher:"教师题变式",homework:"习题变式"})[generated.meta.role];
  const points=generated.meta.marks;
  let prompt="考试 · "+num+"/"+s.count+" · "+label+(points!=null?" · "+points+" 分":"")+"\n\n"+generated.stem;
  const rows=[];
  for(const [i,option] of generated.options.entries()) {
    prompt+="\n\n";rows.push(prompt.length);prompt+=labelOf(i)+". "+option;
  }
  return {...generated,identity:JSON.stringify([s.id,"exam",randomUUID()]),prompt,rows,
    token:randomUUID(),selected:[],written:"",confidence:50};
}

function courseConfig(cmd) {
  const input=cmd.exam;
  if(!input || !["auto","teacher","paper"].includes(input.priority) ||
    !["match","easier","harder"].includes(input.level) || !Number.isInteger(input.count) ||
    input.count<1 || input.count>50)throw Error("考试设置已变化，请重新选择");
  return {set:input.set,revision:input.revision,folder:cmd.folder,docs:input.docs,limited:input.limited===true};
}

// Exam records are local plugin records, never fabricated native chats.
// One atomic session file contains the claim, paper identity and student answer.
class ExamSessions {
  constructor(library,ai) {
    this.library=library;this.ai=ai;this.records=new Map();this.jobs=new Map();this.epoch=0;
    if(!library.root)return;
    this.root=path.join(library.root,"sessions");
    if(!fs.existsSync(this.root))return;
    for(const filename of fs.readdirSync(this.root)) {
      const id=filename.slice(0,-5);
      if(!filename.endsWith(".json") || !examId(id))continue;
      try {
        const s=read(path.join(this.root,filename));
        if(s.id!==id || !Array.isArray(s.history))continue;
        this.records.set(id,s);
        if(s.busy)this.failed(s,"电脑曾中断，已保留本课记录。检查后可手动重试，不会自动发送。");
      } catch {this.readError=true;}
    }
  }
  save(s) {
    s.at=Date.now();s.version=(s.version||0)+1;
    atomic(path.join(this.root,s.id+".json"),s);
    this.records.set(s.id,s);this.epoch++;
  }
  allowed(s,grant,index) {
    const c=this.library.courses.find(t=>t.id===s.config.set);
    return !!c && grant?.id===s.grant && this.library.allowed(c,grant,index.folders);
  }
  entries(grant,index) {
    const out=[];
    for(const s of this.records.values()) {
      if(!this.allowed(s,grant,index))continue;
      const folder=index.folders.find(f=>f.id===s.config.folder);
      const q=s.history.at(-1);
      out.push({id:s.id,title:s.title,folder:s.config.folder,root:folder?.root||"",
        rootName:index.folders.find(f=>f.id===folder?.root)?.name||"",
        kind:"exam",at:s.at,version:s.version,busy:!!s.busy,pending:!!q && !q.submitted,ended:s.ended,
        exam:{n:s.history.length,total:s.count,material:s.names,source:q?.meta.label,
          error:s.error||"",canRetry:!!s.retry,done:!!q?.explanation && s.history.length>=s.count}});
    }
    return out;
  }
  snapshot(id) {
    const s=this.records.get(id);
    return {rows:s.history.filter(q=>q.submitted).map(q=>({key:keyOf(q),prompt:q.prompt,answer:q.submitted,
      feedback:q.feedback?.text||"",confidence:q.confidence,reference:q.meta.label,helped:!!q.helped})),last:this.status(s)};
  }
  status(s) {
    if(s.error)return s.error;
    if(s.busy==="generate")return "正在依据所选原题命制并检查第 "+(s.history.length+1)+" 题…";
    if(s.busy==="grade")return s.preview || "已收卷，正在核对解法…";
    return s.preview || s.latest || s.history.at(-1)?.feedback?.text || "";
  }
  create(cmd,grant,index) {
    const config=courseConfig(cmd);
    const {sources,set}=this.library.resolve(config,grant,index,true);
    const priority=priorityFor(cmd.text,cmd.exam.priority);
    const plan=cmd.exam.full || /整套模拟卷|完整模拟卷|整套试卷/.test(cmd.text) ? blueprint(sources,priority) : null;
    const level=cmd.exam.level!=="match"?cmd.exam.level:
      /降低难度|难度降低|简单一点/.test(cmd.text)?"easier":/提高难度|难度提高|难一点/.test(cmd.text)?"harder":"match";
    // Carry only outcomes on the same authorized source questions. No earlier
    // conversation, answer or paper text is copied into the new session.
    const pool=new Set(references(sources).map(ref=>ref.id));
    const prior=[...this.records.values()].filter(p=>p.grant===grant.id && p.config.set===set.id)
      .sort((a,b)=>a.at-b.at).flatMap(p=>p.history.filter(q=>q.outcome && pool.has(q.meta.source)))
      .slice(-60).map(q=>({outcome:q.outcome,helped:!!q.helped,meta:{source:q.meta.source,topics:q.meta.topics}}));
    const s={id:"exam_"+randomUUID(),title:"考试 · "+set.name,config,priority,level,text:cmd.text,prior,
      grant:grant.id,names:sources.map(d=>d.name).join("、").slice(0,420),plan,count:plan?plan.length:cmd.exam.count,
      history:[],ended:false,owner:randomUUID()};
    this.generate(s,sources);
    return s;
  }
  lock(s,kind,work) {
    if(s.busy || this.jobs.has(s.id))throw Error("本课正在生成");
    s.busy=kind;s.retry="";s.preview="";s.latest="";s.error="";s.ended=false;
    this.save(s);
    const ctrl=new AbortController();
    const task=Promise.resolve().then(()=>work(ctrl.signal)).then(()=>{
      ctrl.signal.throwIfAborted();
      s.busy="";s.preview="";
      this.save(s);
    }).catch(e=>this.failed(s,ctrl.signal.aborted?"请求已中断，未自动重发":e.message))
      .finally(()=>this.jobs.delete(s.id));
    this.jobs.set(s.id,{ctrl,task});
  }
  cancel(grant) {
    for(const [id,job] of this.jobs)if(!grant || this.records.get(id).grant===grant)job.ctrl.abort();
  }
  failed(s,reason) {
    const q=s.history.at(-1);
    s.retry=s.busy==="discuss"?"":s.busy;
    s.busy="";s.preview="";
    s.error=String(reason).slice(0,300);
    if(q?.submitted && s.retry) {
      const prior=q.explanation || "";
      q.feedback=feedback(q,"error",[prior,s.error,"可在「本课」检查后重试。"].filter(Boolean).join("\n\n"));
    }
    this.save(s);
  }
  generate(s,sources) {
    const q=s.history.at(-1);
    if(q)q.feedback=feedback(q,"advancing",q.explanation||"");
    this.lock(s,"generate",async signal=>{
      const generated=await this.ai.generate(sources,s,signal);
      signal.throwIfAborted();
      const next=buildQuestion(generated,s);
      if(q)q.feedback=feedback(q,"done",q.explanation);
      s.history.push(next);
      s.same=false;
    });
  }
  grade(s,q) {
    q.feedback=feedback(q,"waiting","");
    this.lock(s,"grade",async signal=>{
      const result=await this.ai.grade(q,q.image,signal,x=>{
        s.preview=x; q.feedback=feedback(q,"streaming",x);
      });
      signal.throwIfAborted();
      q.explanation=result.text;q.outcome=result.outcome;
      delete q.image;
      q.feedback=feedback(q,"done",result.text,s.history.length<s.count?randomUUID():undefined);
    });
  }
  answer(s,q,receipt,frame) {
    q.submitted=q.options.length?q.selected.map(labelOf).join("、"):q.written.trim()||"见本题手写原稿";
    q.roles=frame.roles;
    if(frame.count)q.image=frame.png;
    q.receipt=receipt;
    q.token=randomUUID();
    this.grade(s,q);
  }
  command(s,cmd,grant,index) {
    if(s.busy && cmd.kind!=="resume")throw Error("生成中");
    if(cmd.kind==="end" || cmd.kind==="pause") {
      s.ended=cmd.kind==="end";this.save(s);return;
    }
    if(cmd.kind==="resume"){s.ended=false;this.save(s);return;}
    const q=s.history.at(-1);
    if(cmd.kind==="retry") {
      if(s.retry==="grade")return this.grade(s,q);
      if(s.retry!=="generate")throw Error("请检查本次请求");
      return this.generate(s,this.library.resolve(s.config,grant,index).sources);
    }
    if(cmd.kind==="next" || /(?:再来|再出|再练|下一).{0,4}(?:题|道)/.test(cmd.text) && q?.submitted) {
      if(!q?.submitted || !q.explanation)throw Error("请先交卷并等待讲评");
      const {sources}=this.library.resolve(s.config,grant,index);
      if(cmd.kind!=="next") {
        s.same=/同类|类似|同样/.test(cmd.text);
        if(s.history.length>=s.count)s.count++;
        if(/降低难度|简单一点/.test(cmd.text))s.level="easier";
        if(/提高难度|难一点/.test(cmd.text))s.level="harder";
      }
      if(s.history.length>=s.count)throw Error("本组已完成");
      this.generate(s,sources);
      return;
    }
    if(!q || s.retry)throw Error("请先检查待处理的请求");
    const question=cmd.text;
    this.lock(s,"discuss",async signal=>{
      const answer=await this.ai.discuss(q,question,signal,x=>{s.preview=x;});
      signal.throwIfAborted();
      if(!q.submitted)q.helped=true;
      q.dialogue=pairs([...(q.dialogue||[]),{question,answer}]);
      s.latest=answer;
    });
  }
  side(id,active,identity) {
    if(!examId(id) || active!==id)return;
    const s=this.records.get(id);
    const q=s?.history.at(-1);
    if(!q || identity!==q.identity)return;
    if(q.submitted)return {policy:"这道考试题已交卷，可结合学生提交讲清楚。",submitted:q.submitted,
      reference:q.explanation?q.answer:undefined};
    return {policy:"这道考试题尚未交卷。解释所问的局部或给提示，不直接揭晓答案。",markHelp:()=>{
      if(s.history.at(-1)===q && !q.submitted && !q.helped) {
        q.helped=true;
        this.save(s);
      }
    }};
  }
}
module.exports={ExamSessions,examId,keyOf,feedback,labelOf,courseConfig};

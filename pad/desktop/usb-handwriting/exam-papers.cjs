const fs=require("node:fs");
const path=require("node:path");
const {randomUUID}=require("node:crypto");
const {anchored,roles,hash,overview,describe,sourceInput,chunksFor,string}=require("./exam-analysis.cjs");
const {catalog,organization}=require("./course-index.cjs");

const read=file=>JSON.parse(fs.readFileSync(file,"utf8"));
function atomic(file,value) {
  fs.mkdirSync(path.dirname(file),{recursive:true});
  const tmp=file+"."+randomUUID()+".tmp";
  try {
    fs.writeFileSync(tmp,JSON.stringify(value),{mode:0o600});
    fs.renameSync(tmp,file);
  } finally {fs.rmSync(tmp,{force:true});}
}
function publicDoc(d) {
  return {id:d.digest,name:d.name,role:d.role,preferred:d.preferred,ready:d.ready,
    n:d.stats.n,summary:describe(d.stats).slice(0,520),issues:d.partial,verified:d.verified};
}
const readyToRead=d=>!d.image || d.verified;
function courseVersion(c) {
  return hash([c.id,c.docs.map(d=>[d.digest,d.preferred,d.verified,d.name])]);
}

// Only the desktop settings panel can add, inspect or publish source files.
// Paired devices receive bounded summaries and opaque IDs after a fresh grant.
class ExamPapers {
  constructor(ctx,ai) {
    this.ctx=ctx;this.ai=ai;
    this.courses=[];
    this.cache=new Map();
    if(!ctx.dataDirectory)return;
    this.root=path.join(ctx.dataDirectory,"exam-v1");
    this.file=path.join(this.root,"courses.json");
    try {this.courses=read(this.file);}
    catch(e){if(e.code!=="ENOENT")this.unreadable=true;}
  }
  allowed(c,grant,folders) {
    return !!grant && c.grant===grant.id && (!c.folder || folders.some(f=>f.id===c.folder));
  }
  available(grant,index,folder) {
    return this.courses.filter(c=>this.allowed(c,grant,index.folders) && c.folder===folder)
      .map(c=>({id:c.id,name:c.name,revision:courseVersion(c),docs:c.docs.map(publicDoc)}));
  }
  sourceFile(c,digest) {
    if(!/^[a-f0-9-]{36}$/.test(c.id) || !/^[a-f0-9]{64}$/.test(digest))throw Error("资料索引无效");
    return path.join(this.root,c.id,digest+".json");
  }
  source(c,d) {
    const file=this.sourceFile(c,d.digest);
    if(!this.cache.has(file)) {
      if(this.cache.size>12)this.cache.clear();
      const value=read(file);
      if(value.digest!==d.digest)throw Error("资料索引已变化");
      this.cache.set(file,value);
    }
    return {...this.cache.get(file),...d};
  }
  partFile(course,doc,chunk) {
    return path.join(this.root,course.id,"parts",hash(["analyze-3",doc.role,chunk])+".json");
  }
  discard(c,d) {
    const file=this.sourceFile(c,d.digest);
    this.cache.delete(file);
    if(!fs.existsSync(file))return;
    const doc=read(file);
    for(const chunk of chunksFor(doc))fs.rmSync(this.partFile(c,doc,chunk),{force:true});
    fs.rmSync(file,{force:true});
  }
  resolve(config,grant,index,starting=false) {
    const c=this.courses.find(item=>item.id===config.set);
    if(!c || !this.allowed(c,grant,index.folders) || c.folder!==config.folder ||
       starting && config.revision!==courseVersion(c))throw Error("课程或授权已变化，请重新选择");
    if(!Array.isArray(config.docs) || !config.docs.length || config.docs.length>30)throw Error("请指定资料");
    const docs=c.docs.filter(d=>config.docs.includes(d.digest));
    if(docs.length!==config.docs.length || docs.some(d=>!d.ready || !readyToRead(d)) ||
      !docs.some(d=>d.stats.n>0) || (!config.limited && docs.some(d=>d.partial)))
      throw Error("资料已变更、未核实或没有可用原题，请在电脑检查资料");
    return {set:c,sources:docs.map(d=>this.source(c,d))};
  }
  save(c) {
    const next=this.courses.filter(t=>t.id!==c.id).concat(c);
    atomic(this.file,next); this.courses=next;
  }
  summary(grant) {
    const folders=grant?catalog(organization(this.ctx.learning),[],grant).folders:[];
    return {authorized:!!grant,folders:folders.map(({id,name})=>({id,name})),
      job:this.job && {id:this.job.id,course:this.job.course,done:this.job.done,total:this.job.total,
        finished:this.job.finished,note:this.job.note},
      courses:this.courses.map(c=>({id:c.id,name:c.name,folder:c.folder,enabled:this.allowed(c,grant,folders),
        docs:c.docs.map(d=>({...publicDoc(d),image:d.image,notices:d.notices,stats:d.stats}))}))};
  }
  async process(job,course,doc,chunks,preferred) {
    const acc={questions:[],evidence:[],warnings:[]};
    try {
      for(const chunk of chunks) {
        const file=this.partFile(course,doc,chunk);
        let result;
        if(fs.existsSync(file))result=read(file);
        else {
          result=await this.ai.analyze(doc.role,chunk,job.abort.signal);
          job.abort.signal.throwIfAborted();
          if(anchored(doc.role)?result.questions.length:result.evidence.length)atomic(file,result);
        }
        for(const k of Object.keys(acc))acc[k].push(...result[k]);
        job.done++;
      }
      const {questions,evidence,warnings}=acc;
      const usable=anchored(doc.role)?questions.length:evidence.length;
      if(!usable)throw Error("未核实到可用"+(anchored(doc.role)?"原题":"范围或教材证据")+"，请检查资料类型、公式和页码。"+(warnings[0]||""));
      const stats=overview(questions), image=!!doc.pages[0].image;
      const partial=!!(warnings.length || doc.notices.some(s=>/跳过|未读|Skipped|image-only/i.test(s)));
      const meta={digest:doc.digest,name:doc.name,role:doc.role,preferred,stats,image,partial,
        verified:!image,ready:!image,notices:[...doc.notices,...warnings].slice(0,40)};
      const current=this.courses.find(c=>c.id===course.id);
      if(!current)throw Error("课程已变化");
      const file=this.sourceFile(course,doc.digest);
      atomic(file,{...doc,...acc});
      this.cache.delete(file);
      this.save({...current,docs:current.docs.filter(d=>d.name!==doc.name && d.digest!==doc.digest).concat(meta)});
      job.note=image?"请对照图片核对识别内容，确认后可选用。":"分析完成。仅统计已核实的资料。";
      const replaced=current.docs.find(d=>d.name===doc.name && d.digest!==doc.digest);
      if(replaced) {
        try {this.discard(course,replaced);}
        catch {job.note+="旧资料缓存未能移除，请检查电脑文件权限。";}
      }
    } catch(e) {
      job.note=job.abort.signal.aborted?"分析已停止，已完成分段下次可复用。":"未替换此前资料。"+e.message;
      job.error=true;
    } finally {job.finished=true;}
  }
  settings(input,grant) {
    if(this.unreadable)throw Error("考试索引无法读取，已保留原文件");
    const {action}=input;
    const summary=()=>this.summary(grant);
    if(action==="list")return summary();
    if(action==="cancel") {
      if(input.job===this.job?.id)this.job?.abort.abort();
      return summary();
    }
    const c=this.courses.find(t=>t.id===input.set);
    if(action==="create") {
      const name=string(input.name,60),folder=input.folder||"";
      if(!name || (folder && !summary().folders.some(f=>f.id===folder)))throw Error("请填写课程名并指定已授权项目");
      if(this.courses.some(t=>t.name===name && t.folder===folder))throw Error("同一项目已有这个资料集");
      const course={id:randomUUID(),name,folder,docs:[]};
      this.save(course);
      return {...summary(),selected:course.id};
    }
    if(!c)throw Error("资料集不存在");
    const d=c.docs.find(d=>d.digest===input.doc);
    if(action==="inspect" && d) {
      const {questions,evidence,pages}=this.source(c,d);
      return {questions,evidence,image:pages[0].image};
    }
    if(action==="publish") {
      if(input.enabled && (!grant || c.folder && !summary().folders.some(f=>f.id===c.folder)))throw Error("请先授权这个项目");
      this.save({...c,grant:input.enabled?grant.id:null});
      return summary();
    }
    if(this.job && !this.job.finished)throw Error("请先等待当前资料分析完成");
    if(action==="upload") {
      const doc=sourceInput(input);
      if(input.pdf && !input.checked)throw Error("请先对照原卷核对公式、表格与页码");
      const duplicate=c.docs.find(row=>row.digest===doc.digest);
      if(duplicate)return {...summary(),notice:"已复用 "+duplicate.name+" 的分析，未请求模型。"};
      if(c.docs.some(row=>row.name===doc.name) && input.replace!==true)
        throw Error("同名资料已存在，请先确认替换或使用其他名称");
      if(!input.consent)throw Error("请确认对所选资料进行模型分析");
      const chunks=chunksFor(doc);
      if(!chunks.length || chunks.length>60)throw Error("分段过多，请单独导入相关章节");
      const job=this.job={id:randomUUID(),course:c.id,total:chunks.length,done:0,finished:false,
        note:"正在分析 "+doc.name,abort:new AbortController()};
      job.task=this.process(job,c,doc,chunks,input.preferred===true);
      return summary();
    }
    if(d && ["remove","prefer","verify"].includes(action)) {
      const docs=c.docs.flatMap(row=>row!==d?[row]:action==="remove"?[]:
        [action==="verify"?{...d,verified:true,ready:true}:{...d,preferred:!!input.preferred}]);
      this.save({...c,docs});
      if(action==="remove")this.discard(c,d);
      return summary();
    }
    throw Error("资料已变化，请重新选择");
  }
}
module.exports={ExamPapers,atomic,read};

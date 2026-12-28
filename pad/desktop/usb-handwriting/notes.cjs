const path = require("node:path");
const {label}=require("./note-label.cjs");
const {randomUUID} = require("node:crypto");
const {readFile,writeFile,readdir,rename,mkdir} = require("node:fs/promises");

const validId = /^note-[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/;
const version = /^[0-9a-f-]{36}$/;

// Only public folder names and IDs leave the host. Placements and source paths stay here.
function projectList(org,session) {
  if (org.version!==1 || !Array.isArray(org.folders) || !org.placements) throw Error("项目格式无法读取");
  const folders=new Map();
  for(const f of org.folders) {
    if(typeof f.id!=="string" || !f.id || folders.has(f.id) || typeof f.name!=="string" || !f.name.trim())
      throw Error("项目无效");
    folders.set(f.id,f);
  }
  const projects=org.folders.filter(f=>f.parentId===null).map(({id,name})=>({id,name}));
  let row=folders.get(org.placements[session]?.folderId);
  const seen=new Set();
  while(row && row.parentId!==null) {
    if(seen.has(row.id)) throw Error("项目层级无效");
    seen.add(row.id);
    row=folders.get(row.parentId);
  }
  return {projects,project:row?.id||""};
}

function summary({uid,version,modified,trash,title,project,tags,favorite,count,outbox,body}) {
  return {uid,version,modified,trash,title,project,tags,favorite,count,dirty:!!outbox,legacy:body===undefined};
}

function fields({title,body="",tags,project,favorite,trash}) {
  if(typeof title!=="string" || !title.trim() || title.length>100 || typeof tags!=="string" || tags.length>180 ||
      typeof project!=="string" || project.length>4096 || typeof body!=="string" || body.length>48000 ||
      typeof favorite!=="boolean" || typeof trash!=="boolean") throw Error("请检查笔记标题、标签和正文长度");
  return {title,body,tags,project,favorite,trash};
}

function snippet(note,project,source,terms) {
  const fields=[["标题",note.title],["标签",note.tags],["项目",project],
    ["正文",source.body],["题干",source.prompt],["讲解",source.feedback]];
  let result,score=-1;
  for(const term of terms) {
    const entry=fields.find(([,field])=>field?.toLowerCase().includes(term));
    if(!entry)return;
    const [field,raw]=entry;
    const weight=["讲解","题干","正文"].includes(field)?term.length:0;
    if(weight>score) {
      score=weight;
      const pretty=label(raw);
      const text=pretty.toLowerCase().includes(term)?pretty:raw;
      const at=text.toLowerCase().indexOf(term);
      const from=Math.max(0,at-26),to=Math.min(text.length,at+term.length+54);
      result={field,excerpt:(from?"…":"")+text.slice(from,to).replace(/\s+/g," ").trim()+(to<text.length?"…":"")};
    }
  }
  return result;
}

class Notes {
  constructor(ctx) {
    this.ctx=ctx;
    this.cache=new Map();
    this.searchText=new Map();
    this.next="";
    this.until=0;
  }
  async folders(identity,force=false) {
    const root=this.ctx.learning?.directory;
    if(!root) return {};
    let session;
    if(identity) {
      try { [session]=JSON.parse(identity); } catch { return {}; }
    }
    if(!force && Date.now()<this.until && this.session===session) return {project:this.current};
    this.until=Date.now()+5000;
    this.session=session;
    try {
      const data=await readFile(path.join(root,"graph","source-organization.json"),"utf8");
      const result=projectList(JSON.parse(data),session);
      this.current=result.project;
      return result;
    } catch(e) {
      this.current="";
      if(e.code==="ENOENT") return {projects:[],project:""};
      if(force) throw Error("未能读取电脑项目，保留原分类");
      return {project:""};
    }
  }
  file(uid) {
    if(typeof uid!=="string" || !validId.test(uid)) throw Error("笔记编号无效");
    return path.join(this.dir,uid+".json");
  }
  async read(uid) {
    const note=JSON.parse(await readFile(this.file(uid),"utf8"));
    if(note.uid!==uid) throw Error("笔记编号不匹配");
    return note;
  }
  remember(note) {
    const {uid,body,prompt,feedback}=note;
    this.cache.set(uid,summary(note));
    this.searchText.set(uid,{body,prompt,feedback});
  }
  search({query,trash},projects) {
    const terms=String(query||"").trim().toLowerCase().split(/\s+/).filter(Boolean);
    if(!terms.length)return [];
    const names=new Map(projects.map(p=>[p.id,p.name]));
    const hits=[];
    for(const note of this.cache.values()) {
      if(note.trash!==!!trash)continue;
      const match=snippet(note,names.get(note.project)||"未分类",this.searchText.get(note.uid),terms);
      if(match)hits.push({uid:note.uid,...match});
    }
    return hits;
  }
  async init() {
    if(this.loaded) return;
    this.dir=path.join(this.ctx.dataDirectory,"notebook");
    await mkdir(this.dir,{recursive:true});
    for(const name of await readdir(this.dir)) {
      if(!name.endsWith(".json") || !validId.test(name.slice(0,-5))) continue;
      const note=await this.read(name.slice(0,-5));
      this.remember(note);
    }
    this.loaded=true;
  }

  // The editable state and the base used for the next three-way merge survive a restart together.
  async store(note) {
    const file=this.file(note.uid);
    await writeFile(file+".tmp",JSON.stringify(note),"utf8");
    await rename(file+".tmp",file);
    this.remember(note);
  }
  async save(input) {
    const old=input.uid==null ? null : await this.read(input.uid);
    const stale=old && input.version!==old.version;
    if(stale && (old.outbox || !input.before || !version.test(input.version)))
      throw Error("笔记已更新。请保留编辑内容，重新打开检查后再保存");
    const next=fields(input.fields);
    next.title=next.title.trim();
    next.tags=[...new Set(next.tags.split(/[，,\s#]+/).filter(Boolean))].join(" ");
    const base=stale ? {...fields(input.before),version:input.version} :
      old?.outbox ? old.outbox.base : old ? {...fields(old),version:old.version} : null;
    const note={...(old||{uid:"note-"+randomUUID(),count:0,prompt:"",feedback:"",png:""}),
      ...next,modified:Date.now(),version:randomUUID(),outbox:{base}};
    await this.store(note);
    return note.uid;
  }

  async run(input,send) {
    await this.init();
    if(input.op==="note") return this.read(input.uid);
    const {projects=[],project}=await this.folders(input.identity,true);
    if(input.op==="searchNotes")return this.search(input,projects);
    const saved=input.op==="saveNote" ? await this.save(input) : undefined;
    let pending,connection,resume;
    if(input.op==="notes") {
      const dirty=[...this.cache.values()].find(n=>n.dirty);
      const local=dirty && await this.read(dirty.uid);
      const push=local && {uid:local.uid,token:local.version,fields:fields(local),base:local.outbox.base};
      const pick=dirty?.uid||this.next;
      const confirm=this.confirm;
      const reply=await send({op:"notes",schema:2,owner:input.owner,projects,project,pick,push,launch:!!input.launch,
        ...(confirm ? {confirm}:{}),...(input.background ? {background:true}:{})});
      if(reply.resume===true)resume=true;
      if(reply.direct) connection={direct:reply.direct,rtt:reply.rtt};
      this.confirm=undefined;
      if(!Array.isArray(reply.index) || reply.index.some(n=>!validId.test(n.uid)||!version.test(n.version)))
        throw Error("请更新平板笔记版本");
      const n=reply.note;
      if(push && (reply.schema!==2 || reply.ack!==push.token || !n))
        throw Error("电脑修改已保存在本机，等待新版平板确认");
      if(n) {
        if(n.uid!==pick || !reply.index.some(r=>r.uid===n.uid && r.version===n.version) ||
            !Number.isSafeInteger(n.modified) || typeof n.trash!=="boolean" ||
            ((!n.trash || reply.schema===2) && (![n.title,n.project,n.tags,n.prompt,n.feedback,n.png].every(v=>typeof v==="string") ||
              (n.png && !/^iVBORw0KGgo[A-Za-z0-9+/=]+$/.test(n.png))))) throw Error("笔记副本不完整");
        if(reply.schema===2) {
          if(typeof n.body!=="string") throw Error("笔记正文不完整，已保留电脑修改");
          fields(n);
        }
        delete n.outbox;
        await this.store(n);
        this.confirm={uid:n.uid,version:n.version};
      }
      const missing=reply.index.filter(n=>{
        const ours=this.cache.get(n.uid);
        return !ours?.dirty && (ours?.version!==n.version || (reply.schema===2 && ours.legacy));
      });
      this.next=missing[0]?.uid||"";
      if(!this.confirm && reply.unconfirmed) {
        const ours=this.cache.get(reply.unconfirmed);
        if(ours && !ours.dirty) this.confirm={uid:ours.uid,version:ours.version};
      }
      pending=missing.length+[...this.cache.values()].filter(row=>row.dirty).length;
    }
    const all=[...this.cache.values()].sort((a,b)=>b.modified-a.modified);
    return {projects,notes:all.filter(n=>!n.trash),trash:all.filter(n=>n.trash && n.title),pending,saved,...(resume ? {resume}:{}),...connection};
  }
}
module.exports={Notes,projectList};

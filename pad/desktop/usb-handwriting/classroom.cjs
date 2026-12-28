const path=require("node:path");
const fs=require("node:fs");
const {randomUUID}=require("node:crypto");
const {examId}=require("./exam-sessions.cjs");
const {organization,catalog,browse,lessonRecord,projectTopics,hash,validId,plain}=require("./course-index.cjs");
const uuid=v=>typeof v==="string" && /^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/.test(v);
const fail=()=>{throw Error("远程学习权限或当前课程已变化，请重新连接");};
const resultMessages={
  blocked:"电脑正在使用其他页面或有未发送内容。回到空白首页后可续学",
  busy:"电脑正在生成，稍后再操作",
  unavailable:"课程已移动或授权已变化，请重新选择",
  missingTopic:"所选知识点已更新或不在授权范围内，请重新选择",
  unconfigured:"请先在电脑设置教学模型",
  rejected:"电脑未接受学习要求，请核对课程后再试",
  empty:"课程已创建，尚未开始。请从最近学习中打开后继续",
  folder:"课程已创建，但归类失败。未调用模型，请在电脑检查目录",
  unknown:"结果还不能确认。请先核对最近学习和本课记录，不会自动重发",
  switched:"电脑已切换页面，请稍后从最近学习进入，未自动重发",
  opened:"已打开本课",started:"电脑已接收学习要求",paused:"已暂停，进度保留在最近学习",
  ended:"本次练习已结束，仍可从课程记录回看",
  examUnavailable:"资料未核实、已更新或不在授权范围。请重新选择考试资料"
};

// One elected native window. No study commands are queued on the server. A
// persisted claim *precedes* both session creation and the paid turn, and a
// lost acknowledgement never becomes permission to POST again.
class Classroom {
  constructor(ctx,device,{route,send,projectView,reviewBody,receipt,clock=Date.now,exam}) {
    Object.assign(this,{ctx,device,route,send,projectView,reviewBody,receipt,clock,exam});
    if(!ctx.dataDirectory || !ctx.learning)return;
    this.file=path.join(ctx.dataDirectory,"classroom.json");
    try {
      const s=JSON.parse(fs.readFileSync(this.file,"utf8"));
      if(s.version===1 && uuid(s.id) && Array.isArray(s.roots) && Array.isArray(s.own) &&
         /^[a-f0-9]{64}$/.test(s.proof) && s.station===device.id)this.state=s;
    } catch(e) { if(e.code!=="ENOENT")this.unreadable=true; }
  }
  persist(next) {
    fs.mkdirSync(path.dirname(this.file),{recursive:true});
    fs.writeFileSync(this.file+".tmp",JSON.stringify(next || {version:1}),{mode:0o600});
    fs.renameSync(this.file+".tmp",this.file);
    this.state=next;
    this.unreadable=false;
  }
  reset() {
    this.pending=this.lease=this.run=this.live=this.job=this.detail=this.wants=this.revision=undefined;
    this.cached=this.stopped=this.topics=undefined;
  }
  revoke() {
    if(this.state)this.exam?.sessions.cancel(this.state.id);
    this.reset();
    this.persist();
  }
  index(fresh=true) {
    // listSessions reads every native chat, including image attachments. Never
    // put that work on the pen preview timer. A directory change, new action
    // or explicit resume always goes through the current permission tree.
    const org=organization(this.ctx.learning);
    const digest=hash(JSON.stringify(org));
    const now=this.clock();
    const reuse=!fresh && this.cached?.digest===digest && now<this.cached.until;
    const base=reuse?this.cached.base:catalog(org,this.ctx.learning.listSessions(),this.state);
    const epoch=this.exam?.sessions.epoch;
    if(reuse && this.cached.epoch===epoch)return this.cached.index;
    const exams=this.exam?.sessions.entries(this.state,base)||[];
    const index=exams.length ? {...base,entries:[...base.entries,...exams].sort((a,b)=>b.at-a.at),
      otherBusy:base.otherBusy || exams.some(e=>e.busy)} : base;
    const delay=index.otherBusy ? 1700 : this.wants?.list || this.wants?.read ? 5000 : 20000;
    this.cached={index,digest,epoch,base,until:reuse?this.cached.until:now+delay};
    return index;
  }
  get enabled(){return !!(this.state || this.pending && this.pending.expires>this.clock());}
  info(full=false) {
    const p=this.pending;
    const s=this.state;
    return {enabled:this.enabled,authorized:!!s,unreadable:this.unreadable,station:this.device.info.station,
      usb:(s||p)?.usb,roots:s?.roots,unfiled:s?.unfiled,
      waiting:!!p && this.enabled,online:!!s && this.live?.until>this.clock(),
      code:(s?.proof || p?.proof)?.slice(0,6).toUpperCase(),
      ...(full ? {choices:organization(this.ctx.learning).folders.filter(f=>f.parentId===null && validId(f.id))
        .map(f=>({id:f.id,name:String(f.name).slice(0,100)}))}:{})};
  }
  async configure(i) {
    if(i.action==="disable") {
      const s=this.state||this.pending, viewer=this.lease?.id;
      const notify=s && viewer && (this.live || this.pending);
      this.revoke();
      if(notify)try {
        const route=await this.route(s.usb);
        if(route.id===s.route)await this.send({op:"learn",owner:viewer,pass:s.id,withdraw:true},s.usb);
      } catch {} // Revocation is effective locally even when the pad is off.
    }
    if(i.action==="release" && i.viewer===this.lease?.id && i.runToken===this.run?.token && this.run) {
      this.run=undefined;
      this.stopped=true;
    }
    if(i.action==="invite") {
      if(this.state || i.consent!==true || !Array.isArray(i.roots))fail();
      const valid=new Set(this.info(true).choices.map(f=>f.id));
      if(i.roots.some(id=>!valid.has(id)))fail();
      this.reset();
      this.pending={id:randomUUID(),usb:i.usb===true,station:this.device.id,
        roots:[...new Set(i.roots)],unfiled:i.unfiled===true,expires:this.clock()+120000};
    }
    if(i.action==="confirm") {
      const p=this.pending;
      if(!p || !p.proof || p.expires<=this.clock() || i.code!==p.proof.slice(0,6).toUpperCase() ||
        p.route!==(await this.route(p.usb)).id)fail();
      const {expires,...grant}=p;
      this.persist({...grant,version:1,own:[],ended:{},receipts:[],nonce:randomUUID()});
      this.reset();
    }
    return this.info(i.action==="settings");
  }
  // Per-connection proof is required before sending even a course title.
  async gate(s,route) {
    if(s.route && s.route!==route.id)fail();
    if(route.connection && this.live?.connection===route.connection && this.live.until>this.clock() && this.state===s)return true;
    const r=await this.send({op:"learn",owner:this.lease.id,pass:s.id,hello:true,
      enroll:!!this.pending,roots:s.roots.length,unfiled:s.unfiled},s.usb);
    if(this.pending && r.revoke){this.revoke();return false;}
    if(!uuid(r.proof))return false;
    const proof=hash(r.proof);
    if(this.pending) {
      if(!s.proof) {s.proof=proof;s.route=route.id;}
      else if(s.proof!==proof){this.revoke();}
      return false;
    }
    if(proof!==s.proof)fail();
    if(r.revoke){this.revoke();return false;}
    const bound=await this.route(s.usb);
    if(bound.id!==s.route || !bound.connection || route.connection && bound.connection!==route.connection)fail();
    this.live={connection:bound.connection,until:this.clock()+5000};
    this.revision=null;
    this.cached=undefined;
    this.wants=r.want||{};
    return true;
  }
  checkPanel({pass,id,runToken},connection) {
    if(!pass || pass!==this.state?.id || !runToken || runToken!==this.run?.token ||
      id!==this.run.id || !connection || this.live?.until<=this.clock() ||
      !this.live || this.live.connection!==connection || !this.lease || this.lease.until<=this.clock())fail();
  }
  take(i) {
    if(!uuid(i.viewer))fail();
    const now=this.clock();
    if(this.lease && this.lease.id!==i.viewer && this.lease.until>now)return false;
    if(this.lease?.id!==i.viewer) {
      this.job=this.run=this.live=undefined;
    }
    this.lease={id:i.viewer,until:now+9000};
    return true;
  }
  snapshot(entry) {
    if(entry.kind==="exam")return this.exam.sessions.snapshot(entry.id);
    if(this.detail?.id===entry.id && this.detail.version===entry.version && !entry.busy)return this.detail;
    const chat=this.ctx.learning.getSession(entry.id);
    if(!chat || chat.id!==entry.id)fail();
    const record=lessonRecord(chat.id,this.projectView(chat.messages),this.reviewBody,chat.messages);
    return this.detail={...record,id:entry.id,version:entry.version};
  }
  async recoverHandIn(index) {
    const check=this.wants?.verify;
    if(!check || !uuid(check.id) || !/^[0-9a-f]{64}$/.test(check.key))return;
    const row=index.entries.find(e=>e.id===check.course);
    if(!row)return;
    const receipt=await this.receipt(check.key,check.id);
    if(!receipt || receipt.state!=="accepted")return;
    // The receipt alone cannot establish which class this mark belongs to.
    // A native answer in the same authorized session must also exist.
    if(!this.snapshot(row).rows.some(q=>q.key===check.key))return;
    return {...receipt,course:row.id};
  }
  packet(i,index) {
    const s=this.state, want=this.wants||{};
    const active=index.entries.find(e=>e.id===this.run?.id);
    if(!active)this.run=undefined;
    const recent=index.entries.find(e=>e.id===s.last && !e.ended) || index.entries.find(e=>!e.ended);
    const block=i.blocked ? "blocked" : index.otherBusy ? "busy" : !i.model ? "unconfigured" : "";
    const receipt=s.receipts.find(r=>r.id===want.receipt);
    const data={nonce:s.nonce,active,recent,blocked:block,hint:resultMessages[block] ||
      (this.stopped?"本课联动已关闭，点「继续学习」可重新打开":""),working:!!this.job,
      receipt:receipt && {...receipt,message:resultMessages[receipt.state]}};
    if(want.list || want.newTask) {
      data.folders=index.folders.slice(0,650).map(({id,name})=>({id,name}));
      data.moreFolders=index.folders.length>650;
      if(want.list)data.list=browse(index,want);
      if(this.exam && want.newTask && typeof want.examFolder==="string") {
        data.papers={folder:want.examFolder,sets:this.exam.sessions.library.available(s,index,want.examFolder)};
      }
    }
    if(want.newTask && validId(want.topicFolder)) {
      const folder=want.topicFolder;
      const filter=plain(want.topicFilter,60).toLocaleLowerCase();
      try {
        if(this.topics?.index!==index || this.topics.folder!==folder) {
          this.topics={index,folder,all:projectTopics(this.ctx.learning,index,folder)};
        }
        const filtered=this.topics.all.filter(({pick})=>pick.name.toLocaleLowerCase().includes(filter));
        const offset=Number.isSafeInteger(want.topicStart)&&want.topicStart>0?want.topicStart:0;
        data.topics={folder,filter,offset,total:filtered.length,
          items:filtered.slice(offset,offset+12).map(({pick,key})=>({key,name:pick.name}))};
      } catch {data.topics={folder,unavailable:true};}
    } else this.topics=undefined;
    if(want.record) {
      const entry=index.entries.find(e=>e.id===want.record);
      if(!entry)data.missing=true;
      else try {
        const {rows,last}=this.snapshot(entry);
        const offset=Number.isSafeInteger(want.historyStart) && want.historyStart>=0?want.historyStart:0;
        const picked=rows.find(r=>r.key===want.item);
        data.record={entry,total:rows.length,last:want.item?undefined:last,offset,itemMissing:!!want.item&&!picked,
          items:rows.slice().reverse().slice(offset,offset+16).map(({key,prompt})=>({key,title:prompt.slice(0,100)})),
          ...(picked ? {picked}:{})};
      } catch {data.missing=true;}
    }
    if(active && (want.read || active.kind!=="exam" && (active.busy || !active.pending))) {
      const text=i.live?.id===active.id ? plain(i.live.text,24000) : "";
      // Never label the previous explanation as the first chunk of a new turn.
      try {data.text=active.kind==="exam"?this.snapshot(active).last:text || (active.busy ? "" : this.snapshot(active).last);}
      catch {data.text="";data.readFailed=true;}
    }
    return data;
  }
  remember(id,state,update={}) {
    const s=this.state;
    const receipts=[{id,state},...s.receipts.filter(r=>r.id!==id)].slice(0,80);
    this.persist({...s,...update,receipts});
  }
  claim(cmd,i,index) {
    const s=this.state;
    if(!uuid(cmd.id) || cmd.nonce!==s.nonce || s.receipts.some(r=>r.id===cmd.id) || this.job)return;
    const next={nonce:randomUUID()};
    const refuse=state=>{this.remember(cmd.id,state,next);};
    const kind=cmd.kind;
    const fresh=kind==="create", send=fresh || kind==="request";
    if(!["create","resume","request","pause","end","retry"].includes(kind) ||
      (cmd.expected||"")!==(this.run?.id||""))return refuse("unavailable");
    const entry=index.entries.find(e=>e.id===cmd.idOfCourse);
    if(fresh) {
      if(cmd.folder!=="" && !index.folders.some(f=>f.id===cmd.folder))return refuse("unavailable");
    } else if(!entry || entry.version!==cmd.version || kind!=="resume" && entry.id!==this.run?.id)return refuse("unavailable");
    if(i.blocked)return refuse("blocked");
    if(index.otherBusy && !(kind==="resume" && entry.busy))return refuse("busy");
    if((send || kind==="retry") && !i.model)return refuse("unconfigured");
    if(send && (typeof cmd.text!=="string" || !cmd.text.trim() || cmd.text.length>4000))return refuse("rejected");
    if(fresh?cmd.mode==="exam":entry.kind==="exam") {
      if(!this.exam)return refuse("examUnavailable");
      this.remember(cmd.id,"unknown",next);
      try {
        const sessions=this.exam.sessions;
        const course=fresh?sessions.create(cmd,s,index):sessions.records.get(entry.id);
        if(!fresh)sessions.command(course,cmd,s,index);
        this.stopped=false;
        this.run=["pause","end"].includes(kind)?undefined:{id:course.id,token:randomUUID()};
        const state={pause:"paused",end:"ended",resume:"opened"}[kind]||"started";
        this.remember(cmd.id,state,{last:course.id});
      } catch {this.remember(cmd.id,"examUnavailable");}
      return;
    }
    if(kind==="retry" || fresh && !["teach","practice",undefined].includes(cmd.mode))return refuse("rejected");
    let topic;
    if(fresh && cmd.topic!=null) {
      try {topic=projectTopics(this.ctx.learning,index,cmd.folder).find(t=>t.key===cmd.topic);}
      catch {return refuse("missingTopic");}
      if(!topic)return refuse("missingTopic");
    }
    const job={id:cmd.id,kind,course:fresh?"":entry.id,version:entry?.version,folder:fresh?cmd.folder:"",
      ...(topic?{topic}:{}),
      mode:cmd.mode==="practice"?"practice":"teach",text:send?cmd.text.trim():"",
      until:this.clock()+45000};
    this.remember(cmd.id,"unknown",next);
    this.job=job;
    return {...job};
  }
  async poll(i) {
    if(!this.enabled)return {enabled:false};
    if(!this.take(i))return {enabled:true,elsewhere:true};
    if(this.job && this.job.until<=this.clock())this.job=undefined;
    const s=this.state||this.pending;
    try {
      const route=await this.route(s.usb);
      if(!await this.gate(s,route))return this.info();
      const index=this.index(false);
      const data=this.packet(i,index);
      if(this.wants?.verify) {
        data.handIn=await this.recoverHandIn(index).catch(()=>undefined);
        if(!data.handIn)this.cached.until=Math.min(this.cached.until,this.clock()+4000);
      }
      const digest=hash(JSON.stringify(data));
      const reply=await this.send({op:"learn",owner:i.viewer,pass:s.id,
        revision:digest,...(this.revision===digest?{}:{data})},s.usb);
      if(!uuid(reply.proof) || hash(reply.proof)!==s.proof)fail();
      if(reply.revoke){this.revoke();return {enabled:false};}
      this.live.until=this.clock()+5500;
      const want=reply.want||{};
      if(want.list && !this.wants?.list || want.record && want.record!==this.wants?.record ||
         want.read && !this.wants?.read || i.live?.turn!==this.lastTurn)this.cached=undefined;
      this.lastTurn=i.live?.turn;
      this.wants=want;
      this.revision=reply.revision;
      const job=reply.cmd && reply.revision===digest && this.claim(reply.cmd,i,this.index());
      // The previous exam remains active until the renderer obtains a permit
      // for a new native session. Its ID must not hide that transition job.
      const local=!this.job && examId(this.run?.id);
      if(this.exam?.owner && this.exam.owner!==this.exam.sessions.records.get(this.run?.id)?.owner)
        await this.exam.end(s.usb);
      if(local && !i.blocked && !job && !reply.cmd && reply.revision===digest && data.active?.id===this.run.id)
        await this.exam.sync(this,index,s);
      return {...this.info(),job,pass:s.id,run:this.run?.id,runToken:this.run?.token,exam:local};
    } catch {
      this.live=this.detail=undefined;
      return {...this.info(),waitingForPad:true};
    }
  }
  async settle(i) {
    const job=this.job, s=this.state;
    if(!job || !s || job.id!==i.id || i.viewer!==this.lease?.id || this.clock()>=job.until)fail();
    if(i.action==="permit") {
      const route=await this.route(s.usb);
      if(job.permitted || this.live?.until<=this.clock() || !this.live || route.id!==s.route ||
          !route.connection || route.connection!==this.live.connection)fail();
      const fresh=job.kind==="create";
      const id=fresh ? i.created : job.course;
      if(!validId(id))fail();
      if(fresh) {
        // The host returns the new ID. It must still be an empty, newly created
        // session, already filed exactly where the learner requested.
        const org=organization(this.ctx.learning);
        const raw=this.ctx.learning.listSessions().find(row=>row.id===id);
        if(!raw || raw.messageCount!==(job.topic?1:0) || raw.kind!==job.mode ||
          (org.placements[id]?.folderId || "")!==job.folder)fail();
        if(job.topic) {
          const marker=this.ctx.learning.getSession(id)?.messages?.[0];
          const picks=marker?.details?.propositions;
          if(marker?.role!=="custom" || marker.customType!=="graph-context" ||
            !Array.isArray(picks) || picks.length!==1 ||
            !["id","name","statement"].every(k=>picks[0]?.[k]===job.topic.pick[k]) ||
            !projectTopics(this.ctx.learning,this.index(),job.folder).some(t=>t.key===job.topic.key))fail();
        }
        if(!job.folder)this.persist({...s,own:[...new Set([...s.own,id])]});
      }
      const index=this.index(), entry=index.entries.find(e=>e.id===id);
      if(!entry || !fresh && entry.version!==job.version ||
        index.otherBusy && !(job.kind==="resume" && entry.busy))fail();
      job.course=id;
      job.permitted=true;
      if(job.kind!=="pause" && job.kind!=="end") {
        const ended={...this.state.ended};
        delete ended[id];
        this.persist({...this.state,last:id,ended});
        this.stopped=false;
        this.run={id,token:randomUUID()};
      }
      return {ok:true};
    }
    if(i.action!=="settle")fail();
    const done={create:"started",request:"started",resume:"opened",pause:"paused",end:"ended"}[job.kind];
    const outcome=job.permitted && i.result==="ok"?done:
      ["unknown","folder","empty","unconfigured","switched","busy","rejected","blocked"].includes(i.result)?i.result:"unknown";
    const update={};
    if(outcome==="paused" || outcome==="ended") {
      this.run=undefined;
      if(outcome==="ended")update.ended={...this.state.ended,[job.course]:job.version};
    }
    this.remember(job.id,outcome,update);
    this.job=undefined;
    this.detail=this.cached=undefined;
    return {ok:true,run:this.run?.id};
  }
}
module.exports={Classroom,resultMessages};

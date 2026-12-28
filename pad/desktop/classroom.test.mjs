import test from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { mkdtempSync, mkdirSync, writeFileSync, rmSync, readFileSync } from "node:fs";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Classroom } from "./usb-handwriting/classroom.cjs";
import { catalog, browse, lessonRecord, hash, projectTopics } from "./usb-handwriting/course-index.cjs";
import { reviewBody } from "./usb-handwriting/feedback.js";
import { nativeTurn, draftPresent } from "./usb-handwriting/study-window.js";

function tree() {
  return {version:1,folders:[
    {id:"math",name:"高等数学",parentId:null},
    {id:"unit",name:"微分学",parentId:"math"},
    {id:"leaf",name:"复合函数",parentId:"unit"},
    {id:"private",name:"不同课程",parentId:null},
    {id:"bad",parentId:"bad"}],
    placements:{q1:{folderId:"leaf"},outside:{folderId:"private"},loop:{folderId:"bad"}}};
}
function session(id,extra={}) {
  return {id,title:id,kind:"teach",messageCount:4,version:2,updatedAt:"2026-03-01T00:00:00Z",...extra};
}
function station(t) {
  const directory=mkdtempSync(join(tmpdir(),"lhpad-lesson-"));
  t.after(()=>rmSync(directory,{recursive:true,force:true}));
  const device={id:randomUUID(),info:{station:"ABCDEF"}};
  const path=join(directory,"graph","source-organization.json");
  mkdirSync(join(directory,"graph"));
  const qa={proof:randomUUID(),device,org:tree(),route:{id:"USB",connection:{}},requests:[],reads:0,ids:[],
    sessions:[session("q1",{pendingQuestion:true}),session("outside"),session("untitled")],now:10000,
    viewer:randomUUID(),want:{list:true},sync(){writeFileSync(path,JSON.stringify(qa.org));}};
  qa.sync();
  const ctx={dataDirectory:directory,learning:{directory,listSessions(){qa.reads++;return qa.sessions;},
    getSession(id){qa.ids.push(id);return {id,messages:qa.messages?.[id]||[]};},
    readGraphFile(file){assert.equal(file,"nodes.jsonl");return qa.nodes||[];}}};
  const services={projectView:m=>m,reviewBody,clock:()=>qa.now,route:async()=>qa.route,
    receipt:async(key,id)=>qa.receipt?.key===key && qa.receipt.id===id ? qa.receipt : undefined,
    async send(p,usb) {
      assert.equal(usb,true);
      qa.requests.push(p);
      if(p.data)qa.data=p.data;
      if(p.hello)return {proof:qa.proof,want:qa.want,revoke:qa.withdraw};
      const cmd=qa.cmd;qa.cmd=undefined;
      return {cmd,proof:qa.proof,revision:p.revision,want:qa.want,revoke:qa.withdraw};
    }};
  qa.boot=()=>{qa.pc=new Classroom(ctx,device,services);};
  qa.boot();
  qa.poll=(params={})=>qa.pc.poll({viewer:qa.viewer,model:true,...params});
  qa.grant=async()=>{
    await qa.pc.configure({action:"invite",roots:["math"],usb:true,consent:true});
    const offer=await qa.poll();
    assert.equal(offer.code,hash(qa.proof).slice(0,6).toUpperCase());
    await qa.pc.configure({action:"confirm",code:offer.code});
    await qa.poll();
  };
  qa.submit=(extra={})=>qa.cmd={nonce:qa.data.nonce,id:randomUUID(),kind:"create",expected:"",
    folder:"leaf",text:"求导",mode:"teach",...extra};
  qa.permit=(job,created)=>qa.pc.settle({viewer:qa.viewer,action:"permit",id:job.id,created});
  qa.done=(job,result="ok")=>qa.pc.settle({viewer:qa.viewer,action:"settle",id:job.id,result});
  return qa;
}

test("an open examination cannot hide a newly claimed native practice job",async t=>{
  const q=station(t);
  await q.grant();
  const id="exam_"+randomUUID();
  q.pc.exam={sessions:{epoch:1,entries:()=>[{id,title:"考试",kind:"exam",folder:"leaf",at:1,version:1}]}};
  q.pc.run={id,token:randomUUID()};
  q.submit({mode:"practice",expected:id});
  const next=await q.poll();
  assert.equal(next.exam,false);
  assert.equal(next.job.mode,"practice");
  assert.equal(q.pc.run.id,id);
  q.sessions.push(session("native",{kind:"practice",messageCount:0}));
  q.org.placements.native={folderId:"leaf"};q.sync();
  await q.permit(next.job,"native");
  await q.done(next.job);
  assert.equal(q.pc.run.id,"native");
});

test("pairing alone cannot browse or run a lesson and an invitation expires without reading history",async t=>{
  const q=station(t);
  assert.equal((await q.poll()).enabled,false);
  assert.equal(q.requests.length,0);
  await assert.rejects(q.pc.configure({action:"invite",roots:["math"],consent:false}));
  await assert.rejects(q.pc.configure({action:"invite",roots:["leaf"],consent:true}));
  await q.pc.configure({action:"invite",roots:["math"],consent:true,usb:true});
  const {code}=await q.poll();
  assert.equal(q.reads,0);
  assert.equal(q.requests[0].data,undefined);
  await assert.rejects(q.pc.configure({action:"confirm",code:"not-a-match"}));
  q.now+=120001;
  await assert.rejects(q.pc.configure({action:"confirm",code}));
  assert.equal((await q.poll()).enabled,false);
});
test("a new route, device proof, or expired viewer cannot reuse the approved channel",async t=>{
  const q=station(t);
  await q.grant();
  assert.equal((await q.poll({viewer:randomUUID()})).elsewhere,true);
  const sent=q.requests.length;
  q.route={id:"iroh",connection:{}};
  assert.ok((await q.poll()).waitingForPad);
  assert.equal(q.requests.length,sent);
  q.route={id:"USB",connection:{}};
  q.proof=randomUUID();
  assert.ok((await q.poll()).waitingForPad);
  assert.equal(q.requests.at(-1).data,undefined);
  assert.throws(()=>q.pc.checkPanel({},q.route.connection));
  q.device.id=randomUUID();
  q.boot();
  assert.equal(q.pc.enabled,false);
});

test("declining an invitation never becomes a grant and reveals no catalog",async t=>{
  const q=station(t);
  await q.pc.configure({action:"invite",roots:["math"],consent:true,usb:true});
  q.withdraw=true;
  assert.equal((await q.poll()).enabled,false);
  assert.equal(q.reads,0);
  assert.equal(q.data,undefined);
});

test("topic lookup is opt-in, evaluates the full provenance and keeps the statement on the host",async t=>{
  const q=station(t);
  const node=(id,chatId)=>({id,name:id,statement:"statement for "+id,provenance:[{chatId}]});
  q.nodes=[node("allow","q1"),node("cross","q1"),node("cross","outside"),
    node("local_file","src_unrelated"),node("lost","q1"),{...node("lost","q1"),provenance:[]}];
  await q.grant();
  assert.equal(q.data.topics,undefined);
  assert.deepEqual(projectTopics(q.pc.ctx.learning,q.pc.index(),"private"),[]);
  q.want={newTask:true,topicFolder:"math"};
  await q.poll();await q.poll();
  assert.deepEqual(q.data.topics.items.map(t=>t.name),["allow"]);
  assert.doesNotMatch(JSON.stringify(q.data),/statement|local_file|cross|src_unrelated/);
  const topic=q.data.topics.items[0].key;
  q.submit({topic,folder:"leaf"});
  assert.equal((await q.poll()).job,undefined);
  assert.equal(q.pc.state.receipts[0].state,"missingTopic");
  await q.poll();
  q.submit({topic,folder:"math"});
  const {job}=await q.poll();
  assert.equal(job.topic.pick.statement,"statement for allow");
  q.sessions.unshift(session("created",{messageCount:1}));
  q.org.placements.created={folderId:"math"};q.sync();
  q.messages={created:[{role:"user",content:"not a marker"}]};
  await assert.rejects(q.permit(job,"created"));
  q.messages.created=[{role:"custom",customType:"graph-context",details:{propositions:[job.topic.pick]}}];
  q.nodes.push(node("allow","outside"));
  await assert.rejects(q.permit(job,"created"));
  q.nodes.pop();
  await q.permit(job,"created");
  await q.done(job);
  assert.doesNotMatch(readFileSync(q.pc.file,"utf8"),/statement/);
});

test("a selected topic uses only the native pick marker; further instructions recheck after navigation", async t=>{
  const calls=[];
  const pick={id:"n_1",name:"复合函数",statement:"先对外层求导"};
  t.mock.method(globalThis,"fetch",async (url,options)=>{
    calls.push([url,JSON.parse(options.body)]);return Response.json({id:"chat1"});
  });
  let path="/";
  const api={safe:()=>true,path:()=>path,navigate:id=>{path="/chat/"+id;},home:()=>{path="/";},
    permit:async()=>{calls.push(["permit",path]);}};
  await nativeTurn({kind:"create",topic:{pick},text:"求导",mode:"teach"},api);
  assert.deepEqual(calls[0][1].graphContext,{propositions:[pick]});
  assert.equal(path,"/chat/chat1");
  calls.length=0;
  await nativeTurn({kind:"request",course:"chat1",text:"换个讲法"},api);
  assert.deepEqual(calls,[["permit","/"],["/api/chat",{chatId:"chat1",input:{type:"text",text:"换个讲法"}}]]);
});

test("only granted descendants are searchable; moving one takes effect without re-enrollment",async t=>{
  const q=station(t);
  q.sessions.push(session("loop"),session("ghost",{kind:"chat"}));
  await q.grant();
  assert.deepEqual(q.data.list.items.map(r=>r.id),["q1"]);
  assert.deepEqual(q.data.folders.map(f=>f.id),["math","unit","leaf"]);
  assert.equal(q.ids.length,0);
  const scope=q.pc.index();
  assert.equal(browse(scope,{folder:"unit",pending:true,query:"高等 复合函数"}).total,1);
  assert.equal(browse(scope,{folder:""}).total,0);
  assert.equal(browse(scope,{query:"outside"}).total,0);
  const reads=q.reads;
  for(let n=0;n<6;n++)await q.poll();
  assert.equal(q.reads,reads);
  q.want={record:"outside"};
  await q.poll();await q.poll();
  assert.ok(q.data.missing);
  assert.deepEqual(q.ids,[]);
  q.org.folders[1].parentId="private";q.sync();
  q.want={list:true};
  await q.poll();await q.poll();
  assert.equal(q.data.list.total,0);
  q.submit();
  assert.equal((await q.poll()).job,undefined);
  assert.equal(q.pc.state.receipts[0].state,"unavailable");
});
test("a stale action cannot resume, change a different course or start a billed turn",async t=>{
  const q=station(t);await q.grant();
  const row=q.data.list.items[0];
  const refuse=async (fields,kind,extra)=>{
    const cmd=q.submit(fields);
    assert.equal((await q.poll(extra)).job,undefined);
    assert.deepEqual(q.pc.state.receipts[0],{id:cmd.id,state:kind});
    await q.poll();
  };
  await refuse({},"blocked",{blocked:true});
  await refuse({},"unconfigured",{model:false});
  await refuse({text:"  "},"rejected");
  await refuse({expected:"different"},"unavailable");
  q.sessions[1].busy=true;
  await refuse({},"busy");
  q.sessions[1].busy=false;
  q.sessions[0].messageCount++;
  await refuse({kind:"resume",idOfCourse:row.id,version:row.version},"unavailable");
});
test("persist once, check the exact new session, and never replay across restart",async t=>{
  const q=station(t);await q.grant();
  const cmd=q.submit({text:"not stored in the journal"});
  const {job}=await q.poll();
  assert.equal(job.id,cmd.id);
  assert.equal(q.pc.state.receipts[0].state,"unknown");
  assert.doesNotMatch(readFileSync(q.pc.file,"utf8"),/not stored/);
  q.want={receipt:cmd.id,list:true};
  q.boot();
  q.cmd=cmd;
  assert.equal((await q.poll()).job,undefined);
  assert.equal(q.data.receipt.state,"unknown");
  await assert.rejects(q.permit(job,"q1"));
  q.submit({folder:""});
  const start=(await q.poll()).job;
  q.sessions.unshift(session("created",{messageCount:0}));
  await q.permit(start,"created");
  await assert.rejects(q.permit(start,"created"));
  await q.done(start);
  const frame=await q.poll();
  assert.deepEqual(q.data.list.items.map(c=>c.id),["created","q1"]);
  assert.equal(q.data.active.id,"created");
  assert.equal(q.pc.state.receipts[0].state,"started");
  const panel={id:"created",pass:frame.pass,runToken:frame.runToken};
  q.pc.checkPanel(panel,q.route.connection);
  assert.throws(()=>q.pc.checkPanel({...panel,id:"q1"},q.route.connection));
  assert.throws(()=>q.pc.checkPanel(panel,{}));
  await q.pc.configure({viewer:q.viewer,action:"release",runToken:randomUUID()});
  assert.equal(q.pc.run.id,"created");
  await q.pc.configure({viewer:q.viewer,action:"release",runToken:frame.runToken});
  assert.equal(q.pc.run,undefined);
  assert.throws(()=>q.pc.checkPanel(panel,q.route.connection));
});
test("a moved course, a transport change or a second viewer cannot finish a pending job",async t=>{
  const q=station(t);await q.grant();
  const row=q.data.list.items[0];
  q.submit({kind:"resume",idOfCourse:row.id,version:row.version});
  const {job}=await q.poll();
  await assert.rejects(q.pc.settle({action:"permit",id:job.id,viewer:randomUUID()}));
  const old=q.route.connection;
  q.route.connection={};
  await assert.rejects(q.permit(job));
  q.route.connection=old;
  q.org.placements.q1.folderId="private";q.sync();
  await assert.rejects(q.permit(job));
  await q.done(job,"unknown");
  assert.equal(q.pc.run,undefined);
});
test("pause retains the native lesson and end hides it from pending until new activity",async t=>{
  const q=station(t);await q.grant();
  const row=q.data.list.items[0];
  for(const kind of ["resume","pause","resume","end"]) {
    q.submit({kind,expected:q.pc.run?.id||"",idOfCourse:row.id,version:row.version});
    const {job}=await q.poll();
    await q.permit(job);await q.done(job);await q.poll();
    assert.equal(q.data.list.items[0].ended,kind==="end");
  }
  q.boot();q.want={list:true,pending:true};
  await q.poll();
  assert.equal(q.data.list.total,0);
  q.sessions[0].messageCount++;
  q.now+=21000;
  await q.poll();
  assert.equal(q.data.list.total,1);
});
test("withdrawal in either direction also revokes running permissions",async t=>{
  for(const source of ["pad","pc"]) {
    const q=station(t);await q.grant();
    if(source==="pc") {
      await q.pc.configure({action:"disable"});
      assert.equal(q.requests.at(-1).withdraw,true);
    } else {
      q.withdraw=true;await q.poll();
    }
    assert.equal(q.pc.enabled,false);
    q.boot();
    assert.equal((await q.poll()).enabled,false);
  }
});

test("a returned hand-in must match the attempt, the authorized class and its actual native answer",async t=>{
  const q=station(t);await q.grant();
  const key=hash(JSON.stringify(["q1","answer","msg",1,"question","quiz"]));
  q.receipt={id:randomUUID(),state:"accepted",key,count:9,version:"v1"};
  const lookup=async (course,id=q.receipt.id)=>{
    q.want={verify:{course,key,id}};
    await q.poll();await q.poll();
    return q.data.handIn;
  };
  assert.equal(await lookup("outside"),undefined);
  assert.deepEqual(q.ids,[]);
  assert.equal(await lookup("q1"),undefined);
  q.messages={q1:[{id:"m",role:"assistant",parts:[{type:"tool-quiz",
    sourceMessageId:"msg",sourceContentIndex:1,toolCallId:"question",input:{question:"private"},
    output:{kind:"quiz",answers:[{label:"4"}]},state:"output-available"}]}]};
  q.sessions[0].messageCount++;
  q.now+=5000;
  assert.equal(await lookup("q1",randomUUID()),undefined);
  assert.deepEqual(await lookup("q1"),{course:"q1",...q.receipt});
  assert.doesNotMatch(JSON.stringify(q.data),/private/);
  q.org.placements.q1.folderId="private";q.sync();
  assert.equal(await lookup("q1"),undefined);
});

test("a history entry matches its exact occurrence, with no solution, reasoning or unrelated messages",()=>{
  const q={type:"tool-quiz",sourceMessageId:"msg-1",sourceContentIndex:2,toolCallId:"reused",
    input:{question:"题干",options:[{label:"4"},{label:"6"}],correctAnswer:"hidden"},
    output:{kind:"quiz",correct:false,confidence:30,answers:[{label:"4"}],optionOrder:{A:2,B:1}},
    state:"output-available"};
  const msgs=[{id:"msg-0",role:"user",parts:[{type:"text",text:"unrelated"}]},
    {id:"msg-1",role:"assistant",parts:[
      {type:"reasoning",text:"never"},{type:"step-start"},q,{type:"step-start"},
      {type:"text",text:"漏乘了内层导数。"},
      {...q,sourceMessageId:"msg-2",input:{question:"not revealed"},state:"input-available"},
    ]}];
  const r=lessonRecord("courseA",msgs,reviewBody);
  assert.equal(r.rows.length,1);
  assert.equal(r.rows[0].key,hash(JSON.stringify(["courseA","answer","msg-1",2,"reused","quiz"])));
  assert.notEqual(r.rows[0].key,lessonRecord("courseB",msgs,reviewBody).rows[0].key);
  assert.equal(r.rows[0].answer,"B · 4");
  assert.equal(r.rows[0].confidence,30);
  assert.match(r.rows[0].feedback,/漏乘/);
  assert.doesNotMatch(JSON.stringify(r),/hidden|never|unrelated|not revealed/);
});
test("native practice marker resolves the original ink, omitting the model solution and auto annotation",()=>{
  const source=[{role:"assistant",id:"pose",content:[{type:"text"},{type:"toolCall",id:"old",name:"problem"}]}];
  const msgs=[{id:"group",role:"assistant",parts:[
    {type:"step-start",sourceMessageId:"pose"},
    {type:"tool-problem",toolCallId:"old",state:"input-available",input:{statement:"求车速",modelSolution:"hidden"}}]},
    {id:"answer",role:"user",parts:[{type:"data-practice-thinking",data:{problemCallId:"old",
      text:"5 m/s\n\n【平板自动说明 · 思考附图 1】hidden"}}]},
    {id:"result",role:"assistant",parts:[{type:"text",text:"路程除以时间。"}]}];
  const r=lessonRecord("A",msgs,reviewBody,source);
  assert.equal(r.rows[0].key,hash(JSON.stringify(["A","thinking","pose",1,"old","problem"])));
  assert.equal(r.rows[0].answer,"5 m/s");
  assert.equal(r.rows[0].feedback,"路程除以时间。");
  assert.doesNotMatch(JSON.stringify(r),/hidden/);
  assert.equal(lessonRecord("A",msgs.slice(0,1),reviewBody,source).rows.length,0);
  assert.equal(lessonRecord("A",msgs,reviewBody,[]).rows.length,0);
});
test("native endpoints create, file, permit and start exactly in order; resume does not post",async t=>{
  const events=[];
  t.mock.method(globalThis,"fetch",async (url,opts)=>{
    const body=JSON.parse(opts.body);
    events.push([url,body]);
    return Response.json({id:"native1"});
  });
  const api={safe:()=>true,path:()=>"/",permit:async id=>events.push(["permit",id]),navigate:id=>events.push(["open",id])};
  const job={kind:"create",mode:"practice",text:"速度\n一道题",folder:"physics"};
  assert.equal(await nativeTurn(job,api),"ok");
  assert.deepEqual(events,[["/api/chats",{title:"速度",kind:"practice"}],
    ["/api/graph/sources",{action:"move",kind:"source",id:"native1",parentId:"physics"}],
    ["permit","native1"],["/api/chat",{chatId:"native1",input:{type:"text",text:job.text}}],["open","native1"]]);
  events.length=0;
  assert.equal(await nativeTurn({kind:"resume",course:"native1"},api),"ok");
  assert.deepEqual(events,[["permit","native1"],["open","native1"]]);
});
test("do not overwrite a draft, turn on a changed page or guess when a request fails",async t=>{
  const doc={querySelector:()=>null,querySelectorAll:()=>[{textContent:"work in progress",closest:()=>null}]};
  assert.equal(draftPresent(doc),true);
  const calls=[];
  t.mock.method(globalThis,"fetch",async url=>{calls.push(url);return Response.json({id:"mine"});});
  const job={kind:"create",text:"task",mode:"teach"};
  assert.equal(await nativeTurn(job,{safe:()=>false}),"blocked");
  assert.equal(calls.length,0);
  let ready=true;
  const api={safe:()=>ready,path:()=>"/",permit:async()=>{ready=false;},navigate:()=>assert.fail()};
  assert.equal(await nativeTurn(job,api),"switched");
  assert.deepEqual(calls,["/api/chats"]);
});
test("even a switch between two allowed idle pages cancels a pending turn",async t=>{
  let path="/chat/owned";
  const calls=[];
  t.mock.method(globalThis,"fetch",async url=>{
    calls.push(url);
    path="/";
    return Response.json({id:"newCourse"});
  });
  const job={kind:"create",text:"导数",mode:"teach"};
  const api={safe:()=>true,path:()=>path,permit:async()=>assert.fail(),navigate:()=>assert.fail()};
  assert.equal(await nativeTurn(job,api),"switched");
  assert.deepEqual(calls,["/api/chats"]);
  api.permit=async()=>{path="/chat/owned";};
  assert.equal(await nativeTurn({kind:"resume",course:"old"},api),"switched");
  assert.deepEqual(calls,["/api/chats"]);
  api.permit=async()=>{};
  assert.equal(await nativeTurn({kind:"request",course:"other",text:"提问"},api),"unknown");
  assert.deepEqual(calls,["/api/chats","/api/chat"]);
});

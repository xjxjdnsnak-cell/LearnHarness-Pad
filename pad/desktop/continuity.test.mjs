import test from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { mkdtemp,readFile,rm,writeFile,mkdir } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { Receipts } from "./usb-handwriting/receipts.cjs";
import { matchesIntent } from "./usb-handwriting/main.js";
import { selectedLetters, feedbackPacket } from "./usb-handwriting/feedback.js";
import { Notes } from "./usb-handwriting/notes.cjs";

test("a native click must still match the tablet selection, confidence and text",()=>{
  const intent={values:["a","b"],confidence:70};
  const entry={type:"answer",answer:{values:["b","a"],confidence:70}};
  assert.ok(matchesIntent(intent,entry));
  assert.ok(!matchesIntent({...intent,values:["a","c"]},entry));
  assert.ok(!matchesIntent({...intent,confidence:90},entry));
  assert.ok(!matchesIntent(intent,{type:"answer",answer:{...entry.answer,dontKnow:true}}));
  assert.ok(matchesIntent({kind:"text",text:" "},{type:"answer",answer:{}}));
  assert.ok(!matchesIntent({kind:"text",text:"6"},{type:"answer",answer:{text:"12"}}));
  assert.ok(matchesIntent({kind:"thinking",text:"展开 "},{type:"thinking",content:{text:"展开"}}));
});

test("a cold reconnect can recover only the submitted option letters, even if text is unchanged",()=>{
  const page={layout:{values:["10","12","6","8"]}};
  const entry={type:"answer",answer:{values:["6"],confidence:70}};
  const selected=selectedLetters(page,entry);
  assert.equal(selected,"C");
  assert.equal(selectedLetters(page,{type:"answer",answer:{values:["6","10"]}}),"A、C");
  assert.equal(selectedLetters(page,{type:"answer",answer:{values:["other"]}}),undefined);
  assert.equal(selectedLetters(page,{type:"thinking"}),undefined);
  const packet=feedbackPacket({selected,body:"done",text:"done",id:"review",revision:"known",ack:"known"});
  assert.equal(packet.text,undefined);
  assert.equal(packet.selected,"C");
});

test("both working notes and trash can be found offline by course, derivation and saved explanation",async t=>{
  const root=await mkdtemp(join(tmpdir(),"lhpad-search-"));
  t.after(()=>rm(root,{recursive:true,force:true}));
  const ctx={dataDirectory:root,learning:{directory:root}};
  await mkdir(join(root,"graph"));
  await writeFile(join(root,"graph","source-organization.json"),JSON.stringify({version:1,
    folders:[{id:"math",name:"高等数学",parentId:null}],placements:{}}));
  const book=new Notes(ctx);
  await book.init();
  for(const trash of [false,true,false])await book.store({uid:"note-"+randomUUID(),title:"复习",body:"草稿",
    tags:"Graph",project:"math",trash,prompt:"求 f'(1)",feedback:"A".repeat(200)+"这里漏乘内层导数，得到12。$"+"x".repeat(27)+"$ 错在最后一步 $4\\times3=12$，$x^20$",
    version:randomUUID(),modified:Date.now(),count:2,png:"must-not-appear"});
  const restart=new Notes(ctx);
  const query="数学 graph 草稿 f' 内层导数";
  for(const trash of [false,true]) {
    const hits=await restart.run({op:"searchNotes",query,trash});
    assert.equal(hits.length,trash?1:2);
    assert.ok(hits.every(hit=>hit.field==="讲解" && hit.excerpt.includes("内层导数") && hit.excerpt.length<100));
    assert.ok(!JSON.stringify(hits).includes("must-not-appear"));
    const rows=await restart.run({op:"searchNotes",query:"错在最后",trash});
    assert.equal(rows.length,hits.length);
    assert.ok(rows.every(r=>r.excerpt.includes("4×3=12，x^20") && !r.excerpt.includes("$")));
    const literal=await restart.run({op:"searchNotes",query:"times",trash});
    assert.ok(literal[0].excerpt.includes("times"));
    assert.deepEqual(await restart.run({op:"searchNotes",query:"物理 内层导数",trash}),[]);
  }
  assert.ok(!JSON.stringify(await restart.run({op:"library"})).includes("内层导数"));
});
import { StudyDevice,noteGrant } from "./usb-handwriting/study-device.cjs";
import { activate } from "./usb-handwriting/backend.cjs";
import { IrohHost } from "./usb-handwriting/iroh.cjs";
import { connectionLabel } from "./usb-handwriting/pairing.js";
import { setTimeout as pause } from "node:timers/promises";

test("per-PC display codes, fixed USB targets and accurate relay status",async t=>{
  const root=await mkdtemp(join(tmpdir(),"lhpad-device-"));
  t.after(()=>rm(root,{recursive:true,force:true}));
  const a=new StudyDevice(join(root,"desk"));
  const b=new StudyDevice(join(root,"other"));
  assert.notEqual(a.id,b.id);
  assert.equal(await a.target(async()=>true),"local.learnharness.pad.iroh");
  assert.equal(await a.target(async()=>false),"local.learnharness.pad");
  a.choose("original");
  assert.equal(new StudyDevice(join(root,"desk")).id,a.id);
  assert.equal(await new StudyDevice(join(root,"desk")).target(()=>assert.fail()),"local.learnharness.pad");
  b.choose("iroh");
  assert.equal(await b.target(()=>assert.fail()),"local.learnharness.pad.iroh");
  assert.throws(()=>b.choose("third-party.package"));
  assert.equal(connectionLabel({direct:"加密中继",rtt:223}),"加密中继 · 223 ms");
  assert.equal(connectionLabel({direct:"IPv6"}),"IPv6 直连");
  assert.ok(!noteGrant({index:[]},false));
  assert.ok(!noteGrant({index:[],shareNotes:false},true));
  assert.ok(noteGrant({index:[]},true));
});

async function host(t,transport) {
  const root=await mkdtemp(join(tmpdir(),"lhpad-peer-"));
  await writeFile(join(root,"iroh.json"),JSON.stringify({enabled:true,requireAccess:true}));
  await mkdir(join(root,"graph"));
  await writeFile(join(root,"graph","source-organization.json"),JSON.stringify({version:1,
    folders:[{id:"P",name:"独立高数项目",parentId:null}],placements:{sample:{folderId:"P"}}}));
  t.mock.method(IrohHost.prototype,"start",async()=>{});
  t.mock.method(IrohHost.prototype,"exchange",transport);
  let call;
  const stop=activate({dataDirectory:root,learning:{directory:root},handle(_,handler){call=handler;return ()=>{};}});
  t.after(async()=>{await stop();await rm(root,{recursive:true,force:true});});
  return call;
}
const fixed={owner:randomUUID(),known:"r1",identity:JSON.stringify(["sample","q1"])};
const sync={...fixed,op:"sync",prompt:"求导"};
const active=msg=>({version:"r1",key:msg.key,count:0,background:true,bookV1:true});

test("a new study-only pairing never receives notebook data even when the student opens the library",async t=>{
  const wire=[];
  let grant=false;
  const call=await host(t,async msg=>{
    wire.push(msg);
    if(msg.probe)return {shareNotes:grant};
    if(msg.op==="notes")return {index:[],schema:2};
    return {...active(msg),shareNotes:grant};
  });
  for(let i=0;i<4;i++)await call(sync);
  await assert.rejects(call({op:"notes",owner:fixed.owner}),/仅做题/);
  assert.ok(wire.at(-1).probe);
  assert.equal(wire.at(-1).op,"access");
  for(const msg of wire)for(const key of ["book","projects","project","pick","push","confirm"])
    assert.ok(!(key in msg));
  grant=true;
  await call({op:"notes",owner:fixed.owner});
  assert.equal(wire.at(-1).projects[0].name,"独立高数项目");
  grant=false;
  await assert.rejects(call({op:"notes",owner:fixed.owner}),/仅做题/);
  assert.ok(wire.at(-1).probe && !wire.at(-1).projects);
});

test("a stalled background export never prevents a read, receipt, action or page change",async t=>{
  const wire=[];
  const call=await host(t,async msg=>{
    wire.push(msg);
    assert.notEqual(msg.op,"notes");
    const book=msg.book && {id:msg.book.id,next:msg.book.offset+msg.book.chunk.length};
    return {...active(msg),shareNotes:true,book,tap:msg.prompt==="提交" ? {index:-1}:null};
  });
  for(let i=0;i<30 && !wire.at(-1)?.book;i++) { await call(sync);await pause(5); }
  const first=wire.at(-1).book;
  assert.ok(first && first.chunk.length<=16384);
  const request=JSON.parse(Buffer.from(first.chunk,"base64"));
  assert.equal(request.project,"P");
  assert.equal(request.background,true);
  await call({...fixed,op:"read",known:""});
  await call({...fixed,op:"receipt",result:{id:randomUUID(),count:0,state:"accepted",version:"r1"}});
  const result=await call({...sync,prompt:"提交"});
  assert.equal(result.tap.index,-1);
  assert.equal(wire.at(-1).result.state,"accepted");
  assert.equal(result.book,undefined);
  await call({...sync,identity:"other-page"});
  assert.equal(wire.at(-1).book,undefined);
  assert.equal(wire.at(-1).result,undefined);
});

test("the exact missing receipt wins over a later click for the same question",async t=>{
  const a={id:randomUUID(),version:"r1",count:1,state:"accepted"};
  const b={...a,id:randomUUID(),state:"unsent"};
  const wire=[];
  const call=await host(t,async msg=>{
    wire.push(msg);
    return {...active(msg),checkId:a.id};
  });
  for(const result of [a,b])await call({...fixed,op:"receipt",offline:true,result});
  const first=await call(sync);
  assert.equal(first.checkId,undefined);
  assert.equal(wire.at(-1).result.id,b.id);
  await call(sync);
  assert.equal(wire.at(-1).result.id,a.id);
  await call({...sync,identity:"elsewhere"});
  assert.equal(wire.at(-1).result,undefined);
});

test("a writing burst pauses a large transfer without restarting or replaying it",async t=>{
  const note={uid:"note-"+randomUUID(),title:"大笔记",body:"笔".repeat(22000),prompt:"求导",
    feedback:"计算",project:"P",tags:"",png:"",count:0,version:randomUUID(),favorite:false,trash:false,modified:Date.now()};
  const index=[{uid:note.uid,version:note.version}];
  const ids=new Set(),packets=[];
  let flash=false;
  const call=await host(t,async msg=>{
    const reply={...active(msg),shareNotes:true};
    if(msg.prompt==="书写")return {...reply,background:false};
    if(msg.bookHold) {flash=true;return reply;}
    if(!msg.book)return reply;
    const {id,offset,chunk,read}=msg.book;
    const exportNote=offset ? ids.has(id) : JSON.parse(Buffer.from(chunk,"base64")).pick===note.uid;
    const payload=Buffer.from(JSON.stringify({index,schema:2,...(exportNote?{note}:{})})).toString("base64");
    const slice=payload.slice(read,read+16384);
    if(exportNote){
      packets.push(read);
      ids.add(id);
    }
    return {...reply,book:{id,next:offset+chunk.length,read,chunk:slice,last:read+slice.length===payload.length}};
  });
  for(let i=0;i<120 && !packets.length;i++){await call(sync);await pause(8);}
  assert.deepEqual(packets,[0]);
  await call({...sync,prompt:"书写"});
  await call(sync);
  assert.ok(flash);
  for(let i=0;i<10 && packets.length<6;i++){await call(sync);await pause(5);}
  assert.deepEqual(packets,[0,16384,32768,49152,65536,81920]);
  assert.equal(ids.size,1);
  assert.equal((await call({op:"note",uid:note.uid})).body,note.body);
});

test("receipt durability, occurrence separation, terminal results and minimization",async t=>{
  const dir=await mkdtemp(join(tmpdir(),"lhpad-receipts-"));
  t.after(()=>rm(dir,{recursive:true,force:true}));
  let book=new Receipts(dir);
  const key="e".repeat(64);
  const a={id:randomUUID(),version:"page-1",state:"accepted",count:176};
  await book.record(key,{...a,text:"sensitive",answer:"sensitive",image:"sensitive"});
  await book.record(key,a);
  book=new Receipts(dir);
  assert.deepEqual(await book.latest(key),{key,...a});
  assert.equal(await book.latest("f".repeat(64)),undefined);
  await assert.rejects(book.record(key,{...a,state:"unsent"}));
  assert.throws(()=>book.record(key,{...a,id:"invalid"}));
  assert.ok(!(await readFile(join(dir,"hand-ins.json"),"utf8")).includes("sensitive"));
  const b={...a,id:randomUUID(),state:"unsent"};
  await book.record(key,b);
  assert.deepEqual(await book.latest(key),{key,...b});
  assert.deepEqual(await book.latest(key,a.id),{key,...a});
  assert.equal(await book.latest("f".repeat(64),a.id),undefined);
});

import { test } from "node:test";
import assert from "node:assert/strict";
import { randomUUID } from "node:crypto";
import { execFileSync } from "node:child_process";
import { join } from "node:path";
import { setTimeout as wait } from "node:timers/promises";
import { Preview, Wireless } from "./usb-handwriting/wireless.cjs";
import { Assembly, Direct } from "./usb-handwriting/direct.cjs";
import { load } from "../../scripts/plugin-loader.cjs";

test("preview applies changed and removed strokes and rejects a stale base", () => {
  const p=new Preview();
  const frame={key:"page",version:"1",base:"",count:1,add:[[4,-1,2,[1,2,3,4]]],remove:[]};
  assert.match(Buffer.from(p.apply(frame),"base64").toString(), /M1 2 3 4/);
  assert.throws(()=>p.apply({...frame,base:"wrong"}));
  assert.throws(()=>p.apply({...frame,key:"other",base:"1"}));
  assert.throws(()=>p.apply({...frame,add:[[4,0,2,["bad",2]]]}));
  assert.equal(p.apply({...frame,base:"1",version:"2",remove:[4],add:[],count:0}),undefined);
});

test("live samples are scoped to a single connection and page, then replaced by confirmed ink", () => {
  const events=[];
  const remote=new Wireless({key:"00".repeat(32)},event=>events.push(event));
  remote.session="active";
  remote.stream={id:"sub",watch:"page",key:"key",serial:0};
  remote.preview.apply({key:"key",version:"v0",count:0,add:[],remove:[]});
  const sample={session:"active",stream:"sub",serial:1,stroke:4,color:-1,width:2,points:[1,2,3,4]};
  remote.receiveInk({...sample,session:"old"});
  remote.receiveInk({...sample,stream:"wrong"});
  assert.equal(events.length,0);
  remote.receiveInk(sample);
  remote.receiveInk(sample);
  assert.equal(events.length,1);
  assert.equal(remote.preview.version,"v0");
  assert.equal(remote.preview.lines.size,0);
  remote.receiveInk({session:"active",stream:"sub",serial:2,clear:4,version:"v1",base:"v0",
    count:1,add:[[66,-1,2,[1,2,3,4]]],remove:[]});
  assert.equal(events[1].clear,4);
  assert.equal(events[1].watch,"page");
  assert.ok(events[1].svg);
  assert.equal(remote.preview.version,"v1");
  remote.receiveInk({...sample,serial:4});
  assert.ok(events.at(-1).reset);
  assert.equal(remote.stream,null);
  assert.equal(remote.preview.version,"");
});

test("large images use ordered direct fragments, without exposing incomplete messages",()=>{
  const incoming=new Assembly(), frames=[];
  const channel={isOpen:()=>true,bufferedAmount:()=>0,sendMessageBinary:bytes=>frames.push(bytes)};
  for(const size of [1,16383,16384,1200000]) {
    const data=Buffer.alloc(size,17);
    Direct.prototype.send.call({channel},data);
    const last=frames.pop();
    for(const frame of frames.splice(0)) assert.equal(incoming.accept(frame),undefined);
    assert.deepEqual(incoming.accept(last),data);
  }
  for(const bad of [Buffer.alloc(0),Buffer.from([1,4]),Buffer.alloc(16385)])
    assert.throws(()=>incoming.accept(bad));
});

test("no data goes to signaling while waiting for ICE or after channel failure",async()=>{
  const remote=new Wireless({key:"00".repeat(32)},()=>{});
  let writes=0;
  remote.socket={send(){writes++},terminate(){}};
  remote.direct={close(){},send(){throw Error("offline")}};
  await assert.rejects(remote.exchange({op:"read"}),/直连/);
  remote.session="active";
  await assert.rejects(remote.exchange({op:"read"}),/中断/);
  assert.equal(writes,0);
  assert.equal(remote.session,"");
  assert.throws(()=>Direct.prototype.connected.call({pc:{getSelectedCandidatePair:()=>({
    local:{type:"host"},remote:{type:"relay"}
  })}}));
});

// Reuse the dedicated fixture from usb.test.mjs. Never add ink to a learner page.
test("installed plugin and Pad use direct ICE, reject offline reads, and rejoin",
  {skip: !process.env.PAD_RELAY_TEST, timeout:90000}, async () => {
  const directory=process.env.PAD_RELAY_TEST;
  let call;
  const stop=load(join(directory,"dist/backend.cjs")).activate({
    dataDirectory:join(directory,"data"), handle(_,fn){call=fn;return ()=>{};}
  });
  const owner=randomUUID();
  const identity=JSON.stringify(["usb-local-check-027e0122","answer","message",2,"question","quiz"]);
  const sync={op:"sync",owner,identity,known:"",prompt:"**无线联动自测**　$\\alpha_{AB}=226^\\circ$　$\\frac{1}{2}$"};
  const read={op:"read",owner,identity,known:""};
  const adb=(...args)=>execFileSync(join(process.env.ANDROID_HOME,"platform-tools/adb"),["-d",...args],{encoding:"utf8"});
  async function connect(){
    let failure;
    for(let i=0;i<28;i++){
      try {return await call(sync);} catch(err){failure=err;await wait(650);}
    }
    throw failure;
  }
  try {
    assert.equal((await call({op:"status"})).paired,true);
    const frame=await connect();
    assert.equal(frame.wireless,true);
    assert.ok(["本地","IPv6","UDP"].includes(frame.direct));
    assert.ok(frame.count>0 && frame.svg);
    assert.equal((await call({...sync,known:frame.version})).svg,undefined);
    assert.ok(adb("exec-out","uiautomator","dump","/dev/tty").includes("无线 已直连"));
    assert.ok(!adb("forward","--list").includes("lhpad-"));
    const final=await call(read);
    assert.ok(final.direct && Number.isFinite(final.rtt));
    console.log("ICE",final.direct,"RTT",final.rtt,"ms");
    assert.equal(final.version,frame.version);
    assert.ok(final.png.startsWith("iVBORw0KGgo"));
    assert.equal(final.wireless,true);
    await assert.rejects(call({...read,identity:identity+"-other"}),/题目不匹配/);
    assert.ok(adb("shell","dumpsys window | grep mCurrentFocus").includes("local.learnharness.pad"));
    adb("shell","input keyevent KEYCODE_HOME");
    try {
      await wait(850);
      await assert.rejects(call(read));
    } finally {
      adb("shell","am start -W -n local.learnharness.pad/.MainActivity");
    }
    const next=await connect();
    assert.equal(next.wireless,true);
    assert.ok(next.direct);
    assert.equal(next.count,frame.count);
    assert.equal((await call(read)).png,final.png);
    console.log("Wireless strokes",frame.count,"PNG bytes",Buffer.from(final.png,"base64").length);
  } finally {
    try {await call({op:"end",owner});} finally {await stop();}
  }
});

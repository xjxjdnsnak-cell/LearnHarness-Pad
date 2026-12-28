import assert from "node:assert/strict";
import test from "node:test";
import {randomUUID} from "node:crypto";
import {mkdtemp,writeFile,rm} from "node:fs/promises";
import {tmpdir} from "node:os";
import {join} from "node:path";
import {setTimeout as sleep} from "node:timers/promises";
import {PictureAsk} from "./usb-handwriting/ask.cjs";

const page={op:"sync",owner:randomUUID(),key:"A",prompt:"本题",figureId:"diagram"};
const identity=JSON.stringify(["test-session"]);
const png="iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=";
const data=JSON.stringify([png,png,png]);

async function fixture(t,stream) {
  const directory=await mkdtemp(join(tmpdir(),"lh-ask-"));
  const side={provider:"test",id:"side"};
  await writeFile(join(directory,"settings.json"),JSON.stringify({agent:{models:{sideQuestion:{model:side}}}}));
  const ask=new PictureAsk({inference:{stream},learning:{directory,getSession(id){
    assert.equal(id,"test-session");
    return {settings:{model:{id:"other",provider:"test"}},messages:["PRIVATE"]};
  }}});
  t.after(async()=>{ask.clear();await rm(directory,{recursive:true,force:true});});
  const packet={token:ask.offer(page).token,id:randomUUID(),group:randomUUID(),offset:0,total:data.length,
    chunk:data,question:"为什么？"};
  const send=extra=>ask.receive({...packet,...extra},identity,page.prompt);
  const poll=()=>ask.offer(page);
  async function until(phase) {
    for(let i=0;i<100 && poll().phase!==phase;i++) await sleep(10);
    assert.equal(poll().phase,phase);
  }
  return {ask,packet,send,poll,until};
}

test("replayed chunks, lost responses and renewed polls do not repeat a billed turn",async t=>{
  const calls=[];
  let release;
  const gate=new Promise(r=>{release=r;});
  const {packet,send,poll,until}=await fixture(t,async function*(request){
    calls.push(request);
    yield {type:"thinking_delta",delta:"SECRET"};
    yield {type:"text_delta",delta:"可见"};
    await gate;
    yield {type:"done",message:{content:[{type:"thinking",thinking:"HIDDEN"},{type:"text",text:"可见回答"}],stopReason:"stop"}};
  });
  const chunk=data.slice(0,64);
  send({chunk});send({chunk});
  assert.equal(poll().offset,64);
  send({offset:66});
  assert.equal(calls.length,0);
  send({offset:64,chunk:data.slice(64)});
  send({});
  await until("streaming");
  assert.equal(poll().text,"可见");
  assert.equal(calls.length,1);
  const request=calls[0];
  assert.equal(request.purpose,"user");
  assert.equal(request.model.id,"side");
  assert.match(request.context.systemPrompt,/先讲他圈的那一步/);
  assert.match(request.context.systemPrompt,/不寒暄/);
  assert.doesNotMatch(JSON.stringify(request.context.messages),/先讲他圈的那一步/);
  assert.equal(request.context.messages[0].content.filter(x=>x.type==="image").length,3);
  assert.doesNotMatch(JSON.stringify(request.context),/PRIVATE/);
  release();await until("done");
  assert.equal(poll().text,"可见回答");
  send({});send({});
  assert.equal(calls.length,1);
  send({id:randomUUID(),question:"继续",chunk:""});
  await until("done");
  assert.equal(calls.length,2);
  const content=JSON.stringify(calls[1].context);
  assert.match(content,/可见回答/);
  assert.doesNotMatch(content,/SECRET|HIDDEN/);
  send({id:packet.id});
  assert.equal(calls.length,2);
});

test("switches invalidate old uploads, stop cancels generation and no missing end counts as success",async t=>{
  let calls=0,signal;
  const {ask,packet,send,poll,until}=await fixture(t,async function*(request){
    calls++;signal=request.signal;
    yield {type:"text_delta",delta:"partial"};
    if (calls!==2) await new Promise(r=>signal.addEventListener("abort",r,{once:true}));
  });
  send({});await until("streaming");
  send({stop:true});
  assert.ok(signal.aborted);
  assert.equal(poll().phase,"stopped");
  send({id:randomUUID()});await until("error");
  assert.equal(poll().text,"partial");
  send({id:randomUUID()});await until("streaming");
  const fresh=ask.offer({...page,key:"B"});
  assert.ok(signal.aborted);
  assert.notEqual(fresh.token,packet.token);
  assert.equal(fresh.text,undefined);
  assert.equal(send({}),false);
  assert.equal(calls,3);
});

test("restore only completed pairs on this page, isolate new selection, drop aborted answers",async t=>{
  const calls=[];
  const {send,until,poll}=await fixture(t,async function*(r){
    calls.push(r.context.messages);
    if(calls.length===1) {
      yield {type:"text_delta",delta:"不完整回答"};
      await new Promise(done=>r.signal.addEventListener("abort",done,{once:true}));
      return;
    }
    yield {type:"done",message:{stopReason:"stop",content:[{type:"text",text:"完整解答"}]}};
  });
  const thread=Array.from({length:6},(_,i)=>({question:"问题"+i,answer:"回答"+i}));
  send({page:page.key,thread});
  await until("streaming");
  send({stop:true});
  assert.equal(poll().phase,"stopped");
  send({id:randomUUID(),question:"换个角度"});
  await until("done");
  assert.equal(calls[1].length,13);
  assert.deepEqual(calls[1].map(m=>m.role),[...Array(6).fill(["user","assistant"]).flat(),"user"]);
  assert.doesNotMatch(JSON.stringify(calls[1]),/不完整回答/);
  send({id:randomUUID(),group:randomUUID(),page:"B",thread,context:"其他题目"});
  await until("done");
  assert.deepEqual(calls[2].map(m=>m.role),["user"]);
  assert.doesNotMatch(JSON.stringify(calls[2]),/其他题目|问题0|完整解答/);
});

test("incomplete or malformed image sets cannot start inference",async t=>{
  let calls=0;
  const {send,poll}=await fixture(t,async function*(){calls++;});
  send({chunk:"[]",total:2});
  assert.equal(poll().phase,"error");
  send({id:randomUUID(),total:9000000});
  assert.equal(poll().phase,"error");
  assert.equal(calls,0);
});

test("quoted formula and feedback stay ordered, text-only, and scoped to this selection",async t=>{
  const requests=[];
  const {send,poll,until}=await fixture(t,async function*(request){
    requests.push(request);
    yield {type:"done",message:{stopReason:"stop",content:[{type:"text",text:"答复"}]}};
  });
  assert.equal(poll().quotes,true);
  const tex=String.raw`$\frac{x_1^2}{2}$`;
  const chunk=JSON.stringify([{from:"prompt",text:tex},{from:"feedback",text:"同时平方"}]);
  send({kind:"quotes",total:chunk.length,chunk});
  await until("done");
  const content=requests[0].context.messages[0].content;
  assert.deepEqual(content.map(c=>c.text),["题目：\n本题","引用 1（题干）\n"+tex,"引用 2（本题 AI 反馈）\n同时平方","追问：为什么？"]);
  assert.ok(content.every(c=>c.type==="text"));
  send({id:randomUUID(),kind:"quotes",question:"继续推导"});
  await until("done");
  const messages=requests[1].context.messages;
  assert.deepEqual(messages.map(m=>m.role),["user","assistant","user"]);
  assert.equal(messages[1].content[0].text,"答复");
  assert.deepEqual(messages[2].content,[{type:"text",text:"追问：继续推导"}]);
  const invalid=JSON.stringify([{from:"hidden",text:"PRIVATE"}]);
  send({id:randomUUID(),group:randomUUID(),kind:"quotes",chunk:invalid,total:invalid.length});
  assert.equal(poll().phase,"error");
  assert.equal(requests.length,2);
});

test("interleaved prompt, two ink crops and feedback keep global numbers across chunks and follow-ups",async t=>{
  const calls=[];
  const {send,poll,until}=await fixture(t,async function*(req){
    calls.push(req.context.messages[0].content);
    yield {type:"done",message:{stopReason:"stop",content:[{type:"text",text:"已解释"}]}};
  });
  assert.equal(poll().mixed,true);
  const items=[{from:"prompt",text:"$x_1$"},{from:"ink"},{from:"feedback",text:"平方"},{from:"ink"}];
  const images=[png,"/9j/AQ==","/9j/Ag=="];
  const data=JSON.stringify({items,images});
  const first={kind:"mixed",chunk:data.slice(0,52),total:data.length};
  send(first);send(first);
  assert.equal(poll().offset,52);
  assert.equal(calls.length,0);
  send({...first,offset:52,chunk:data.slice(52)});
  await until("done");
  const parts=calls[0].map(c=>c.text??c.data);
  assert.match(parts[1],/上下文图/);
  assert.deepEqual(parts.slice(2,-1),[png,"引用 1（题干）\n$x_1$","引用 2（手写草稿局部）",images[1],
    "引用 3（本题 AI 反馈）\n平方","引用 4（手写草稿局部）",images[2]]);
  send({kind:"mixed",id:randomUUID(),question:"再问"});
  await until("done");
  assert.deepEqual(calls[1].slice(0,-1),calls[0].slice(0,-1));
  assert.equal(calls[1].at(-1).text,"追问：为什么？");
  const chunk=JSON.stringify({items:items.slice(1),images});
  send({kind:"mixed",group:randomUUID(),id:randomUUID(),total:chunk.length,chunk});
  await until("done");
  assert.equal(calls[2][3].text,"引用 1（手写草稿局部）");
  assert.doesNotMatch(calls[2].at(-1).text,/已解释/);
});

test("mixed requests reject missing crops, unexpected sources and excess selections",async t=>{
  let calls=0;
  const {send,poll}=await fixture(t,async function*(){calls++;});
  for (const items of [
    [{from:"ink"},{from:"ink"},{from:"feedback",text:"f"}],
    [{from:"ink"},{from:"hidden",text:"private"}],
    [{from:"ink"},...Array(8).fill({from:"prompt",text:"p"})]
  ]) {
    const chunk=JSON.stringify({items,images:[png,png]});
    send({id:randomUUID(),group:randomUUID(),kind:"mixed",chunk,total:chunk.length});
    assert.equal(poll().phase,"error");
  }
  assert.equal(calls,0);
});

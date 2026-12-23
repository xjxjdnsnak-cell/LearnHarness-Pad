import WebSocket from "ws";
import assert from "node:assert/strict";
import {randomBytes} from "node:crypto";
import {once} from "node:events";
import {Agent} from "node:https";
import {setTimeout as wait} from "node:timers/promises";
const url=process.env.PAD_SIGNAL_TEST||"ws://127.0.0.1:19490/signal";
const secret=()=>randomBytes(32).toString("hex");
const list=[];
async function connect(tag,side){
 const s=new WebSocket(url,{agent:url.startsWith("wss:")?new Agent({proxyEnv:process.env}):undefined,
   headers:{Authorization:"Bearer "+side+"-"+tag},handshakeTimeout:8500});
 list.push(s);
 s.frames=[];
 s.on("error",()=>{});
 s.on("message",(m,bin)=>s.frames.push(bin?m:m.toString()));
 await once(s,"open");return s;
}
async function frame(s){
 for(let i=0;i<120;i++){
  if(s.frames.length)return s.frames.shift();
  await wait(50);
 }
 throw Error("Timeout");
}
try{
 const a=secret(),b=secret();
 const d=await connect(a,"d"), q=await connect(b,"p");
 assert.equal(await frame(d),"waiting");assert.equal(await frame(q),"waiting");
 await assert.rejects(connect(a,"d"));
 const p=await connect(a,"p");
 assert.equal(await frame(d),"ready");assert.equal(await frame(p),"ready");
 const msg=randomBytes(80);p.send(msg);
 assert.deepEqual(await frame(d),msg);
 assert.equal(q.frames.length,0);
 p.close();
 assert.equal(await frame(d),"waiting");
 const p2=await connect(a,"p");
 assert.equal(await frame(d),"ready");assert.equal(await frame(p2),"ready");
 const end=once(p2,"close");p2.send("rejected");
 assert.equal((await end)[0],1008);
 console.log("OK 2 isolated rooms, duplicate rejection, data, close, reconnect, text rejection");
}finally{list.forEach(ws=>ws.terminate())}

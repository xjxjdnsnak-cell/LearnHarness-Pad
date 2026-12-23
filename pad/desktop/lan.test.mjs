import test from "node:test";
import assert from "node:assert/strict";
import {mkdtemp,rm} from "node:fs/promises";
import {tmpdir,networkInterfaces} from "node:os";
import {join} from "node:path";
import {once} from "node:events";
import {randomUUID} from "node:crypto";
import {WebSocket} from "ws";
import {Lan} from "./usb-handwriting/lan.cjs";
import {activate} from "./usb-handwriting/backend.cjs";

const ipv4=Object.values(networkInterfaces()).flat().some(a=>a && !a.internal &&
  /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|169\.254\.)/.test(a.address));

test("local pairing requires matching approval, consumes one code and reconnects with a saved identity",
 {skip:!ipv4,timeout:20000},async()=>{
  const dir=await mkdtemp(join(tmpdir(),"pad-lan-"));
  let server=new Lan(dir);
  const connect=(route,token)=>new WebSocket("wss://127.0.0.1:"+server.config.port+"/"+route,{
    ca:server.config.cert,servername:"lhpad.local",headers:{Authorization:"Bearer "+token}
  });
  try {
    const invite=await server.inviteCode();
    assert.match(invite.qr,/^data:image\/png;base64,/);
    assert.ok(invite.expires-Date.now()<=120000);
    const secret=server.invite.secret;
    const ws=connect("pair",secret);
    const hello=JSON.parse((await once(ws,"message"))[0]);
    assert.equal(hello.code,server.status().code);
    assert.throws(()=>server.confirm("wrong"));
    assert.equal(server.status().lan,false);
    const grant=once(ws,"message");
    server.confirm(hello.code);
    const {device}=JSON.parse((await grant)[0]);
    assert.equal(server.status().lan,true);
    assert.throws(()=>server.confirm(hello.code));
    await assert.rejects(once(connect("pair",secret),"open"));
    await assert.rejects(once(connect("link",secret),"open"));
    server.stop();
    server=new Lan(dir);
    await server.start();
    const link=connect("link",device.token);
    assert.ok(JSON.parse((await once(link,"message"))[0]).session);
    link.close();
    await server.inviteCode();
    server.invite.expires=Date.now()-1;
    await assert.rejects(once(connect("pair",server.invite.secret),"open"));
    assert.equal(server.config.device.token,device.token);
  } finally {server.stop();await rm(dir,{recursive:true,force:true});}
});

test("an unpaired LAN selection cannot send a question over USB or the public transport",
 {skip:!ipv4,timeout:15000},async()=>{
  const dir=await mkdtemp(join(tmpdir(),"pad-only-"));
  let call;
  const stop=activate({dataDirectory:dir,handle(_,fn){call=fn;return ()=>{};}});
  try {
    const qr=await call({op:"lan",action:"invite"});
    assert.ok(qr.local && qr.qr);
    const state=await call({op:"lan",action:"cancel"});
    assert.equal(state.expires,undefined);
    assert.ok(!JSON.stringify(state).includes("token"));
    await assert.rejects(call({op:"sync",owner:randomUUID(),identity:"qa",prompt:"local only",known:""}),/扫码/);
    await assert.rejects(call({op:"lan",action:"mode",local:false}),/尚未配对/);
  } finally {await stop();await rm(dir,{recursive:true,force:true});}
});

import test from "node:test";
import assert from "node:assert/strict";
import {createCipheriv,createDecipheriv,randomBytes} from "node:crypto";
import {mkdtemp,rm,writeFile} from "node:fs/promises";
import {createServer} from "node:https";
import {join} from "node:path";
import {tmpdir} from "node:os";
import {once} from "node:events";
import {setTimeout as wait} from "node:timers/promises";
import {WebSocketServer} from "ws";
import forge from "node-forge";
import {Roam,endpoint} from "./usb-handwriting/roam.cjs";

test("signal settings accept WSS only, without URL credentials or query tokens",()=>{
  assert.equal(endpoint("wss://example.org"),"wss://example.org/signal");
  for(const url of ["http://example.org","ws://example.org","wss://name@example.org",
    "wss://example.org/signal?t=1","wss://example.org/other"]) assert.throws(()=>endpoint(url));
});

test("enrollment needs confirmation, rotates secrets and restores a local-first connection",{timeout:15000},async()=>{
  const dir=await mkdtemp(join(tmpdir(),"pad-roam-"));
  const {pki,md}=forge,keys=pki.rsa.generateKeyPair(2048);
  const cert=pki.createCertificate();
  cert.publicKey=keys.publicKey;
  cert.validity.notBefore=new Date(Date.now()-10000);
  cert.validity.notAfter=new Date(Date.now()+60000);
  cert.setSubject([{name:"commonName",value:"localhost"}]);
  cert.setIssuer(cert.subject.attributes);
  cert.setExtensions([{name:"subjectAltName",altNames:[{type:7,ip:"127.0.0.1"}]}]);
  cert.sign(keys.privateKey,md.sha256.create());
  const ca=pki.certificateToPem(cert);
  await writeFile(join(dir,"signal-ca.pem"),ca);
  const server=createServer({cert:ca,key:pki.privateKeyToPem(keys.privateKey)});
  const wss=new WebSocketServer({server});
  let link=new Roam(dir);
  try{
    server.listen(0,"127.0.0.1");
    await once(server,"listening");
    const socket=once(wss,"connection");
    const qr=await link.invite("wss://127.0.0.1:"+server.address().port);
    assert.ok(qr.startsWith("data:image/png"));
    const [ws,req]=await socket;
    const key=link.offer.key;
    assert.ok(!req.headers.authorization.includes(key.toString("hex")));
    const nonce=randomBytes(16).toString("hex"),iv=randomBytes(12);
    const cipher=createCipheriv("aes-256-gcm",key,iv);
    cipher.setAAD(Buffer.from("pad/ice1"));
    ws.send(Buffer.concat([iv,cipher.update(JSON.stringify({code:"123456",nonce})),cipher.final(),cipher.getAuthTag()]));
    for(let n=0;n<50&&!link.status().code;n++)await wait(20);
    assert.equal(link.status().code,"123456");
    await assert.rejects(link.confirm("999999"));
    assert.equal(link.paired,false);
    const reply=once(ws,"message");
    await link.confirm("123456");
    const [packet]=await reply;
    const decipher=createDecipheriv("aes-256-gcm",key,packet.subarray(0,12));
    decipher.setAAD(Buffer.from("desktop/ice1"));
    decipher.setAuthTag(packet.subarray(-16));
    const grant=JSON.parse(Buffer.concat([decipher.update(packet.subarray(12,-16)),decipher.final()]));
    assert.equal(grant.nonce,nonce);
    assert.notEqual(grant.key,key.toString("hex"));
    assert.notEqual(grant.nearby.device.key,grant.key);
    assert.ok(!JSON.stringify(link.status()).includes(grant.key));
    await assert.rejects(link.confirm("123456"));
    link.stop();
    link=new Roam(dir);
    assert.equal(link.near.config.signal.token,"d-"+grant.room);
    await assert.rejects(link.exchange({op:"sync"}),/同网/);
    assert.ok(!link.remote);
    link.forget();
    assert.equal(new Roam(dir).paired,false);
  }finally{
    link.stop();
    for(const socket of wss.clients)socket.terminate();
    wss.close();
    server.close();
    await rm(dir,{recursive:true,force:true});
  }
});

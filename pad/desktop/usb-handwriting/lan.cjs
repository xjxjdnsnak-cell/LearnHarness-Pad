const {WebSocketServer,WebSocket}=require("ws");
const {createServer}=require("node:https");
const {networkInterfaces}=require("node:os");
const {randomBytes,randomUUID,generateKeyPairSync,X509Certificate}=require("node:crypto");
const {readFileSync,existsSync,mkdirSync,writeFileSync,renameSync}=require("node:fs");
const {join}=require("node:path");
const {Wireless}=require("./wireless.cjs");

function certificate() {
  const {pki,md}=require("node-forge");
  const keys=generateKeyPairSync("rsa",{modulusLength:2048,
    privateKeyEncoding:{format:"pem",type:"pkcs1"},publicKeyEncoding:{format:"pem",type:"spki"}});
  const cert=pki.createCertificate();
  cert.serialNumber="01"+randomBytes(15).toString("hex");
  cert.publicKey=pki.publicKeyFromPem(keys.publicKey);
  cert.validity.notBefore=new Date(Date.now()-86400000);
  cert.validity.notAfter=new Date(Date.now()+10*365*86400000);
  const names=[{name:"commonName",value:"lhpad.local"}];
  cert.setSubject(names);
  cert.setIssuer(names);
  cert.setExtensions([{name:"subjectAltName",altNames:[{type:2,value:"lhpad.local"}]},
    {name:"basicConstraints",cA:true}]);
  cert.sign(pki.privateKeyFromPem(keys.privateKey),md.sha256.create());
  return {key:keys.privateKey,cert:pki.certificateToPem(cert),id:randomBytes(8).toString("hex")};
}

function interfaces() {
  return Object.values(networkInterfaces()).flat().filter(a=>a && a.family==="IPv4" && !a.internal &&
    /^(10\.|192\.168\.|172\.(1[6-9]|2\d|3[01])\.|169\.254\.)/.test(a.address))
    .sort((a,b)=>Number(a.address.startsWith("169.254."))-Number(b.address.startsWith("169.254.")));
}
function local(address) {
  if(address==="127.0.0.1") return true;
  const ip=address.split(".").map(Number);
  return interfaces().some(a=>{
    const mask=a.netmask.split(".").map(Number);
    return a.address.split(".").every((n,i)=>((Number(n)^ip[i])&mask[i])===0);
  });
}
function advertise(id,port) {
  const dns=require("multicast-dns")();
  const service="_lhpad._tcp.local",instance="pad-"+id+"."+service,host="pad-"+id+".local";
  dns.on("error",()=>{}); // Wi-Fi may block multicast. The QR also contains local addresses.
  dns.on("query",({questions})=>{
    if(!questions.some(q=>[service,instance,host].includes(q.name.toLowerCase()))) return;
    dns.respond({answers:[
      {name:service,type:"PTR",ttl:30,data:instance},
      {name:instance,type:"SRV",ttl:30,data:{port,target:host,priority:0,weight:0}},
      {name:instance,type:"TXT",ttl:30,data:[Buffer.from("v=1")]},
      ...interfaces().map(a=>({name:host,type:"A",ttl:30,data:a.address}))
    ]});
  });
  return dns;
}

class Lan {
  constructor(dir,emit) {
    this.dir=dir;
    this.file=join(dir,"lan.json");
    this.config=existsSync(this.file)?JSON.parse(readFileSync(this.file,"utf8")):{};
    this.emit=emit;
  }
  save(next) {
    mkdirSync(this.dir,{recursive:true});
    writeFileSync(this.file+".tmp",JSON.stringify(next),{mode:0o600});
    renameSync(this.file+".tmp",this.file);
    this.config=next;
  }
  status() {
    return {lan:!!this.config.device,local:!!this.config.local,online:!!this.channel?.session,
      expires:this.invite?.expires,code:this.claim?.code};
  }
  async start() {
    if(this.starting) return this.starting;
    if(this.server) return;
    if(!this.config.cert) this.save({...this.config,...certificate()});
    const server=createServer({key:this.config.key,cert:this.config.cert,handshakeTimeout:6000},
      (_,res)=>res.writeHead(404).end());
    const wss=new WebSocketServer({noServer:true,perMessageDeflate:false,maxPayload:6<<20});
    server.on("connection",socket=>{if(!local(socket.remoteAddress))socket.destroy();});
    server.on("upgrade",(req,socket,head)=>{
      const auth=req.headers.authorization;
      const enrolled=req.url==="/link" && this.config.device && auth==="Bearer "+this.config.device.token;
      const pairing=req.url==="/pair" && this.invite && !this.claim &&
        this.invite.expires>Date.now() && auth==="Bearer "+this.invite.secret;
      if(!this.config.local || !(enrolled||pairing)) return socket.destroy();
      wss.handleUpgrade(req,socket,head,ws=>{
        ws.on("error",()=>{});
        if(enrolled) this.attach(ws);
        else {
          const code=String(require("node:crypto").randomInt(100000,1000000));
          this.claim={ws,code};
          ws.once("close",()=>{if(this.claim?.ws===ws) this.cancel();});
          ws.send(JSON.stringify({code}));
        }
      });
    });
    this.server=server;
    this.starting=new Promise((resolve,reject)=>{
      server.once("error",err=>{
        if(err.code==="EADDRINUSE" && !server.listening) {
          server.once("error",reject);
          server.listen(0,"0.0.0.0");
        } else reject(err);
      });
      server.once("listening",resolve);
      server.listen(this.config.port||0,"0.0.0.0");
    });
    try {
      await this.starting;
      const port=server.address().port;
      if(this.config.port!==port) this.save({...this.config,port});
      this.dns=advertise(this.config.id,port);
    } catch(err) {this.stop();throw err;}
    finally {this.starting=null;}
  }
  attach(ws) {
    this.channel?.close();
    const session=randomUUID();
    const channel=this.channel=new Wireless({...this.config.device,local:true},this.emit);
    channel.direct={connected:()=>"局域网",send:bytes=>ws.send(bytes),close:()=>ws.terminate()};
    const timeout=setTimeout(()=>ws.terminate(),7000);
    ws.once("close",()=>{
      clearTimeout(timeout);
      if(this.channel===channel){this.channel=null;channel.close();}
    });
    ws.on("message",(bytes,binary)=>{
      if(this.channel!==channel || !binary) return ws.terminate();
      try {channel.receiveDirect(session,bytes);clearTimeout(timeout);}
      catch {ws.terminate();}
    });
    ws.send(JSON.stringify({session}));
  }
  endpoint() {
    const {id,port,cert}=this.config;
    const ips=interfaces().map(a=>a.address);
    const hosts=(ips.some(ip=>!ip.startsWith("169.254."))?ips.filter(ip=>!ip.startsWith("169.254.")):ips).slice(0,12);
    const pin=new X509Certificate(cert).fingerprint256.replaceAll(":","").toLowerCase();
    return {id,hosts,port,pin};
  }
  async inviteCode() {
    this.cancel();
    this.save({...this.config,local:true});
    await this.start();
    const {id,hosts,port,pin}=this.endpoint();
    if(!hosts.length) throw Error("请先连接局域网或手机热点");
    const secret=randomBytes(24).toString("hex");
    const qr=await require("qrcode").toDataURL("LHPAD1:"+JSON.stringify({id,hosts,port,pin,secret}),
      {width:560,margin:4,errorCorrectionLevel:"M"});
    this.invite={secret,expires:Date.now()+120000};
    this.timer=setTimeout(()=>this.cancel(),120000);
    return {...this.status(),qr};
  }
  confirm(code) {
    if(!this.claim || this.claim.code!==code || this.claim.ws.readyState!==WebSocket.OPEN ||
       !this.invite || this.invite.expires<=Date.now()) throw Error("配对已失效，请重新扫码");
    const {ws}=this.claim;
    this.claim=null;
    this.cancel();
    const device={token:randomBytes(32).toString("hex"),key:randomBytes(32).toString("hex")};
    this.save({...this.config,local:true,device,requireAccess:true});
    this.channel?.close();
    ws.send(JSON.stringify({device}),()=>ws.close());
    return this.status();
  }
  cancel() {
    clearTimeout(this.timer);
    this.invite=null;
    const pending=this.claim;
    this.claim=null;
    pending?.ws.close(1000,"cancelled");
  }
  stop() {
    this.cancel();
    this.channel?.close();
    this.channel=null;
    this.dns?.destroy();
    this.dns=null;
    this.server?.close();
    this.server=null;
  }
  async exchange(msg) {
    await this.start();
    if(!this.channel?.session) {
      if(msg.op==="end") return {ended:true};
      throw Error(this.config.device?"等待局域网直连 · 请打开平板应用，确认同一网络":"请在电脑显示配对码，用平板扫码");
    }
    return this.channel.exchange(msg);
  }
}
module.exports={Lan};

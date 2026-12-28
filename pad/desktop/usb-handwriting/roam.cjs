const {randomBytes,X509Certificate}=require("node:crypto");
const {join}=require("node:path");
const {existsSync,readFileSync}=require("node:fs");
const WebSocket=require("ws");
const {Agent}=require("node:https");
const {Lan}=require("./lan.cjs");
const {Wireless,seal,open}=require("./wireless.cjs");

const secret=()=>randomBytes(32).toString("hex");
const defaultEndpoint="wss://learnharness-pad-signal.learnharness-pad.workers.dev/signal";
function endpoint(input) {
  let url;
  try { url=new URL(input); } catch {}
  if(url?.protocol!=="wss:" || url.username || url.password || url.search || url.hash ||
      !["/","/signal"].includes(url.pathname) || url.host.length>200)
    throw Error("请输入信令服务地址，如 wss://signal.example.org/signal");
  return url.origin+"/signal";
}

class Roam {
  constructor(dir,emit) {
    this.near=new Lan(join(dir,"roaming"),emit);
    this.emit=emit;
    const file=join(dir,"signal-ca.pem");
    this.ca=existsSync(file)?readFileSync(file,"utf8"):undefined;
  }
  get paired(){return !!this.near.config.signal;}
  status(){
    return {roaming:this.paired,endpoint:this.near.config.signal?.url||defaultEndpoint,
      ...(this.offer?{cross:true,expires:this.offer.expires,code:this.offer.claim?.code,
        issue:this.offer.issue}:{}),route:this.near.channel?.path || this.remote?.path};
  }
  async invite(input) {
    const url=endpoint(input||defaultEndpoint);
    this.cancel();
    const key=secret(),room=secret();
    const qrData={url,key,room};
    if(this.ca) qrData.pin=new X509Certificate(this.ca).fingerprint256.replaceAll(":","").toLowerCase();
    const qr=await require("qrcode").toDataURL("LHPAD2:"+JSON.stringify(qrData),
      {width:560,margin:4,errorCorrectionLevel:"M"});
    const ws=new WebSocket(url,{ca:this.ca,agent:this.ca?undefined:new Agent({proxyEnv:process.env}),
      headers:{Authorization:"Bearer d-"+room},
      handshakeTimeout:7500,perMessageDeflate:false,maxPayload:65536});
    const offer=this.offer={ws,url,key:Buffer.from(key,"hex"),expires:Date.now()+120000};
    offer.timer=setTimeout(()=>this.cancel(),120000);
    const lost=()=>{
      if(this.offer!==offer)return;
      offer.claim=null;
      offer.issue="信令服务未连接，请检查地址和网络后刷新";
    };
    ws.on("error",lost);
    ws.on("close",lost);
    ws.on("message",(bytes,binary)=>{
      if(this.offer!==offer || offer.expires<=Date.now())return;
      if(!binary){offer.claim=null;return;}
      try{
        const msg=open(offer.key,bytes,true);
        if(!offer.claim && typeof msg.code==="string" && /^[1-9]\d{5}$/.test(msg.code) &&
           typeof msg.nonce==="string" && /^[0-9a-f]{32}$/.test(msg.nonce))
          offer.claim={code:msg.code,nonce:msg.nonce};
      }catch{ws.terminate();}
    });
    return qr;
  }
  async confirm(code){
    const offer=this.offer;
    if(!offer?.claim || offer.claim.code!==code)throw Error("请核对平板上的数字");
    const {ws,key,url,claim}=offer;
    await this.near.start();
    if(this.offer!==offer || offer.claim!==claim || offer.expires<=Date.now() || ws.readyState!==WebSocket.OPEN)
      throw Error("配对已失效，请重新扫码");
    const device={key:secret(),token:secret()};
    const room=secret(),sessionKey=secret();
    const nearby={...this.near.endpoint(),device};
    const grant={nonce:claim.nonce,key:sessionKey,room,nearby};
    const signal={url,token:"d-"+room,key:sessionKey,ca:this.ca};
    this.near.save({...this.near.config,local:true,device,signal,requireAccess:true});
    this.localUntil=Date.now()+2100;
    this.near.channel?.close();
    this.remote?.close();
    this.remote=null;
    ws.send(seal(key,grant,true));
    this.cancel();
  }
  cancel(){
    const offer=this.offer;
    this.offer=null;
    if(!offer)return;
    clearTimeout(offer.timer);
    if(offer.ws.readyState===WebSocket.OPEN)offer.ws.close();
    else offer.ws.terminate();
  }
  stop(){
    this.cancel();
    this.near.stop();
    this.remote?.close();
    this.remote=null;
  }
  forget(){
    this.stop();
    this.near.save({});
  }
  async start(){
    if(!this.near.server)this.localUntil=Date.now()+2100;
    await this.near.start();
  }
  async exchange(msg){
    if(!this.paired)throw Error("请扫码完成跨网配对");
    if(msg.op!=="end")await this.start();
    if(this.near.channel?.session){
      this.remote?.close();
      this.remote=null;
      return this.near.exchange(msg);
    }
    if(msg.op==="end" && !this.remote)return {ended:true};
    if(Date.now()<this.localUntil)throw Error("正在寻找同网平板");
    this.remote??=new Wireless(this.near.config.signal,this.emit);
    return this.remote.exchange(msg);
  }
}
module.exports={Roam,endpoint};

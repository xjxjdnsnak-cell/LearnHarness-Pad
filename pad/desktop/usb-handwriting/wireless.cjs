const { createCipheriv, createDecipheriv, randomBytes, randomUUID } = require("node:crypto");
const WebSocket = require("ws");
const {Agent}=require("node:https");

const {Direct}=require("./direct.cjs");
const {deferDemoForFigure}=require("./demo-packet.cjs");
function seal(key, value,signal=false) {
  const iv = randomBytes(12);
  const cipher = createCipheriv("aes-256-gcm", key, iv);
  cipher.setAAD(Buffer.from(signal?"desktop/ice1":"desktop"));
  return Buffer.concat([iv, cipher.update(JSON.stringify(value)), cipher.final(), cipher.getAuthTag()]);
}

function open(key, bytes,signal=false) {
  const cipher = createDecipheriv("aes-256-gcm", key, bytes.subarray(0,12));
  cipher.setAAD(Buffer.from(signal?"pad/ice1":"pad"));
  cipher.setAuthTag(bytes.subarray(-16));
  return JSON.parse(Buffer.concat([cipher.update(bytes.subarray(12,-16)),cipher.final()]).toString());
}

// Only numeric path coordinates reach the preview. The submitted image always
// comes from the tablet's Ink renderer and never from this approximation.
class Preview {
  lines = new Map();
  version = "";
  key = "";
  apply(frame) {
    if (frame.base && (frame.base !== this.version || frame.key !== this.key))
      throw new Error("正在重新同步笔迹");
    const lines = new Map(frame.base ? this.lines : []);
    for (const id of frame.remove) lines.delete(id);
    for (const [id,argb,width,points] of frame.add) {
      if (!points.length || points.length % 2 || !points.every(Number.isFinite) || !Number.isFinite(width))
        throw new Error("无效笔迹");
      const color = (argb & 0xffffff).toString(16).padStart(6,"0");
      const d = "M"+points.join(" ")+(points.length === 2 ? "l0.001 0" : "");
      const path = '<path d="'+d+'" stroke="#'+color+'" stroke-opacity="'+(argb>>>24)/255+'" stroke-width="'+width+'"/>';
      lines.set(id,{points,path});
    }
    if (lines.size !== frame.count) throw new Error("正在重新同步笔迹");
    this.lines = lines;
    this.roles = frame.roles;
    this.version = frame.version;
    this.key = frame.key;
    if (!lines.size) {this.box=this.svg=undefined;return;}
    let l=Infinity,t=Infinity,r=-Infinity,b=-Infinity;
    const paths = [];
    for (const id of [...lines.keys()].sort((x,y)=>x-y)) {
      const {points,path} = lines.get(id);
      paths.push(path);
      for (let i=0;i<points.length;i+=2) {
        l=Math.min(l,points[i]); t=Math.min(t,points[i+1]);
        r=Math.max(r,points[i]); b=Math.max(b,points[i+1]);
      }
    }
    this.box=[l-16,t-16,r-l+32,b-t+32];
    const box=this.box.join(" ");
    const svg='<svg xmlns="http://www.w3.org/2000/svg" viewBox="'+box+
      '" fill="none" stroke-linejoin="round" stroke-linecap="round">'+paths.join("")+'</svg>';
    this.svg=Buffer.from(svg).toString("base64");
    return this.svg;
  }
}

class Wireless {
  constructor(pair,emit) {
    this.emit=emit;
    this.pair=pair;
    this.key=Buffer.from(pair.key,"hex");
    this.preview=new Preview();
    this.reset();
  }
  reset() {
    clearInterval(this.ping);
    this.direct?.close();
    this.direct=null;
    this.path="";
    this.rtt=undefined;
    if (this.stream) this.emit({watch:this.stream.watch,reset:true});
    this.stream=null;
    this.push=false;
    this.session="";
    this.seq=0;
    this.prompt=null;
    this.figureId=null;
    this.pending?.fail();
  }
  close() {
    this.reset();
    clearInterval(this.keepAlive);
    clearTimeout(this.watchdog);
    this.socket?.terminate();
    this.socket=null;
  }
  connect() {
    if(this.pair.local) return;
    if (this.socket || this.direct) return;
    const {url,token,ca}=this.pair;
    if (!url.startsWith("wss://")) throw new Error("请重新配对");
    const socket=this.socket=new WebSocket(url,{
      ca, agent:ca?undefined:new Agent({proxyEnv:process.env}),
      headers:{Authorization:"Bearer "+token}, perMessageDeflate:false,
      handshakeTimeout:7000, maxPayload:128<<10
    });
    const lost=()=>{if(this.socket===socket) this.close();};
    // The rendezvous connection is only kept while discovering a route.
    const heartbeat=()=>{
      if (this.socket!==socket) return;
      clearTimeout(this.watchdog);
      this.watchdog=setTimeout(lost,50000);
    };
    socket.on("open",()=>{
      heartbeat();
      if(!ca) this.keepAlive=setInterval(()=>{
        if(socket.readyState===WebSocket.OPEN) socket.ping();
      },20000);
    });
    socket.on("pong",heartbeat);
    socket.on("ping",heartbeat);
    socket.on("error",lost);
    socket.on("close",lost);
    socket.on("message",(data,binary)=>{
      if(this.socket!==socket) return;
      try {
        if(!binary) {this.reset(); return;}
        const msg=open(this.key,data,true);
        if(msg.hello && !this.direct) {
          const session=msg.hello;
          const direct=this.direct=new Direct(
            fields=>{
              if(this.socket===socket) socket.send(seal(this.key,{session,...fields},true));
            },
            bytes=>this.receiveDirect(session,bytes),
            ()=>{if(this.direct===direct) this.close();}
          );
          direct.session=session;
        } else if(this.direct && msg.session===this.direct.session) this.direct.signal(msg);
      } catch {lost();}
    });
  }
  pack(data){return this.pair.iroh?data:seal(this.key,data);}
  receiveDirect(session,bytes) {
    const reply=this.pair.iroh?bytes:open(this.key,bytes);
    if(!this.session) {
      if(reply.hello!==session) throw Error("平板直连会话不匹配");
      this.path=this.direct.connected();
      this.session=session;
      this.push=reply.push===true;
      clearInterval(this.keepAlive);
      clearTimeout(this.watchdog);
      const socket=this.socket;
      this.socket=null;
      socket?.close();
      const probe=()=>{
        if(this.session!==session) return;
        if(this.probe && Date.now()-this.probe>(this.pair.iroh?45000:10000)) return this.close();
        if(this.probe) return;
        this.probe=Date.now();
        try { this.direct.send(this.pack({session,ping:this.probe,rtt:this.rtt,path:this.path})); }
        catch {this.close();}
      };
      this.probe=null;
      this.ping=setInterval(probe,3000);
      probe();
      this.notify?.();
    } else if(reply.pong && reply.pong===this.probe) {
      this.rtt=Math.max(0,Date.now()-this.probe);
      this.probe=null;
    } else if(reply.stream) this.receiveInk(reply);
    else if(this.pending && this.pending.id===reply.id) this.pending.finish(reply);
  }
  stats() { return {wireless:true,direct:this.path,rtt:this.rtt}; }
  receiveInk(event) {
    const stream=this.stream;
    if(!stream || event.session!==this.session || event.stream!==stream.id ||
        !Number.isSafeInteger(event.serial) || event.serial<=stream.serial) return;
    const {watch,key}=stream;
    try {
      if(event.serial!==stream.serial+1) throw new Error("missing batch");
      stream.serial=event.serial;
      if(event.version) {
        const svg=this.preview.version===event.version ? this.preview.svg : this.preview.apply({...event,key});
        this.emit({...this.stats(),watch,clear:event.clear,count:event.count,version:event.version,svg,box:this.preview.box,roles:this.preview.roles});
      } else {
        const {stroke,points,color,width,at,clear}=event;
        this.emit({...this.stats(),watch,stroke,points,color,width,at,clear});
      }
    } catch {
      // Only a complete snapshot can repair a gap. Drop the old subscription.
      this.stream=null;
      this.preview=new Preview();
      this.emit({watch,reset:true});
    }
  }
  async exchange(message) {
    if (message.op==="end" && !this.session) return {ended:true};
    this.connect();
    if (!this.session && message.launch) {
      await new Promise(resolve=>{
        const timer=setTimeout(resolve,2000);
        this.notify=()=>{clearTimeout(timer);resolve();};
      });
      this.notify=null;
    }
    if (!this.session) throw new Error(this.direct ? "正在尝试直连 · 不经中继，失败自动重试" :
      this.socket?.readyState===WebSocket.OPEN ? "等待平板，请打开 Learn Harness Pad 并启用直连" : "正在连接信令服务 · 可改用 USB");
    const id=randomUUID();
    const startVersion=this.preview.version;
    const data={...message,session:this.session,seq:++this.seq,id};
    delete data.watch;
    if (message.op==="sync") {
      if(this.emit && this.push && message.watch) {
        if(this.stream?.watch!==message.watch || this.stream.key!==message.key) {
          this.stream={watch:message.watch,key:message.key,id:randomUUID(),serial:0};
        }
        data.stream=this.stream.id;
      } else this.stream=null;
      if (this.prompt?.key===message.key && this.prompt.text===message.prompt) delete data.prompt;
      if (message.figureId===this.figureId) delete data.figure;
      deferDemoForFigure(data);
      if(this.preview.version!==message.known || this.preview.key!==message.key) data.known="";
    }
    const reply=await new Promise((resolve,reject)=>{
      const timer=setTimeout(()=>this.close(),["read","notes"].includes(message.op)?40000:8000);
      const clear=()=>{clearTimeout(timer); this.pending=null;};
      this.pending={id,finish:value=>{clear();resolve(value);},
        fail:()=>{clear();reject(new Error("无线连接中断，请等待重连"));}};
      try { this.direct.send(this.pack(data)); } catch { this.close(); }
    });
    if (reply.error) {this.prompt=null;this.figureId=null;throw new Error(reply.error);}
    if (message.op==="notes") {this.prompt=null;this.figureId=null;}
    if (message.op==="sync") {
      if(reply.key!==message.key) throw new Error("无线题目不匹配");
      this.prompt={key:message.key,text:message.prompt};
      this.figureId=reply.figureId;
      reply.streaming=!!data.stream;
      if(this.preview.key===message.key && this.preview.version!==startVersion && this.preview.version) {
        const {version,lines,box,svg}=this.preview;
        return {...this.stats(),streaming:true,key:message.key,
          ...reply,version,svg,box:this.preview.box,count:lines.size,figureId:reply.figureId,roles:this.preview.roles,tap:reply.tap,ask:reply.ask,
          feedbackRevision:reply.feedbackRevision,advance:reply.advance};
      }
      if (reply.add) {
        try { reply.svg=this.preview.apply(reply); }
        catch(error) {this.preview=new Preview();throw error;}
        delete reply.add;
        delete reply.remove;
        reply.box=this.preview.box;
      }
    }
    return {...reply,...this.stats()};
  }
}
module.exports={ Wireless, Preview, seal, open };

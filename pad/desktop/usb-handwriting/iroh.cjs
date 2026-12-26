const {spawn}=require("node:child_process");
const {randomUUID,randomBytes}=require("node:crypto");
const fs=require("node:fs"),path=require("node:path"),readline=require("node:readline");
const {Wireless}=require("./wireless.cjs");

class IrohHost {
  constructor(dir,emit){
    this.dir=dir;
    this.emit=emit;
    this.file=path.join(dir,"iroh.json");
    this.cfg=fs.existsSync(this.file)?JSON.parse(fs.readFileSync(this.file,"utf8")):{};
  }
  save(next){
    fs.mkdirSync(this.dir,{recursive:true});
    fs.writeFileSync(this.file+".tmp",JSON.stringify(next),{mode:0o600});
    fs.renameSync(this.file+".tmp",this.file);
    this.cfg=next;
  }
  status(){
    return {iroh:!!this.cfg.peer,experimental:!!this.cfg.enabled,
      ...(this.invitation?{irohInvite:true,code:this.pending?.code,expires:this.invitation.expires}:{}),
      ...(this.cfg.enabled?{online:!!this.channel?.session,route:this.channel?.path,paired:true}:{} )};
  }
  async start(){
    if(this.ready)return this.ready;
    if(!this.cfg.key)this.save({key:randomBytes(32).toString("hex")});
    const bin=path.resolve(this.dir,"../dist");
    const exe=path.join(bin,"runtime","python.exe");
    if(!fs.existsSync(exe))throw Error("请安装完整的 iroh 实验版电脑插件");
    const child=this.child=spawn(exe,["-u","-X","utf8",path.join(bin,"iroh_host.py")],
      {windowsHide:true,env:{...process.env,HTTP_PROXY:"",HTTPS_PROXY:"",ALL_PROXY:"",NO_PROXY:"*"},cwd:bin,stdio:["pipe","pipe","ignore"]});
    this.ready=new Promise((resolve,reject)=>{
      const fail=()=>{
        clearTimeout(timer);
        if(child===this.child)this.stop();
        reject(Error("iroh 启动失败，请检查实验版运行库和网络"));
      };
      const timer=setTimeout(fail,18000);
      child.on("error",fail);
      child.on("exit",fail);
      child.stdin.on("error",fail);
      child.stdin.write(JSON.stringify({key:this.cfg.key})+"\n");
      readline.createInterface({input:child.stdout}).on("line",line=>{
        if(child!==this.child)return;
        try{
          const msg=JSON.parse(line);
          if(msg.ticket){clearTimeout(timer);resolve(msg.ticket);}
          else this.receive(msg);
        }catch{fail();}
      });
    });
    return this.ready;
  }
  write(cid,packet,authorize=false){
    if(this.child?.stdin.writable)this.child.stdin.write(JSON.stringify({cid,packet,authorize})+"\n");
  }
  receive({cid,peer,packet,route,closed}){
    if(closed){
      if(cid===this.pending?.cid)this.pending=null;
      if(cid===this.cid){this.channel?.close();this.channel=null;this.cid=null;}
      return;
    }
    if(packet.pong && cid===this.cid)this.peerRoute=packet.route;
    if(route==="unknown" && cid===this.cid)route=this.peerRoute;
    const label=({ipv4:"iroh IPv4",ipv6:"iroh IPv6",relay:"加密中继"})[route]||"iroh";
    if(this.channel && cid===this.cid){
      this.channel.path=label;
      try{this.channel.receiveDirect(this.session,packet);}
      catch{this.channel.close();}
    }else if(peer===this.cfg.peer && this.cfg.enabled && !packet.token){
      this.attach(cid,label);
    }else if(this.invitation && !this.pending && packet.token===this.invitation.token &&
      Date.now()<this.invitation.expires && typeof packet.code==="string" && /^[1-9]\d{5}$/.test(packet.code)){
      this.pending={cid,peer,code:packet.code,label};
    }else this.write(cid,null);
  }
  attach(cid,label){
    this.channel?.close();
    this.cid=cid;
    this.peerRoute=null;
    this.session=randomUUID();
    const channel=this.channel=new Wireless({local:true,iroh:true,key:""},this.emit);
    channel.direct={connected:()=>channel.path||label,send:p=>this.write(cid,p),close:()=>this.write(cid,null)};
    this.write(cid,{session:this.session},true);
  }
  async invite(){
    this.cancel();
    const ticket=await this.start();
    const token=randomBytes(32).toString("hex");
    const qr=await require("qrcode").toDataURL("LHI1:"+JSON.stringify({ticket,token}),{width:700,margin:4});
    this.invitation={token,expires:Date.now()+120000};
    this.timer=setTimeout(()=>this.cancel(),120000);
    return qr;
  }
  confirm(code){
    const p=this.pending;
    if(!p || p.code!==code || !this.invitation || this.invitation.expires<=Date.now())throw Error("iroh 配对已失效");
    this.save({...this.cfg,enabled:true,peer:p.peer,requireAccess:true});
    this.pending=null;
    this.cancel();
    this.attach(p.cid,p.label);
  }
  cancel(){
    clearTimeout(this.timer);
    if(this.pending)this.write(this.pending.cid,null);
    this.pending=null;
    this.invitation=null;
  }
  stop(){
    this.cancel();
    this.channel?.close();
    this.channel=null;
    this.cid=null;
    const child=this.child;
    this.child=null;
    this.ready=null;
    if(child){
      child.stdin.end();
      setTimeout(()=>{if(child.exitCode===null)child.kill();},2500).unref();
    }
  }
  mode(on,forget=false){
    if(on&&!this.cfg.peer)throw Error("请先扫码配对");
    this.stop();
    this.save(forget?{}:{...this.cfg,enabled:on});
  }
  async exchange(msg){
    if(!this.channel?.session){
      if(msg.op==="end")return {ended:true};
      await this.start();
      throw Error("iroh · 等待平板自动连接");
    }
    return this.channel.exchange(msg);
  }
}
module.exports={IrohHost};

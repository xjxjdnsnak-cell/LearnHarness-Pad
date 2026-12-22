// Only ICE/SDP reaches the rendezvous. A reliable, ordered RTCDataChannel
// carries the separately protected Pad packets. Never create a TURN candidate.
const CHUNK=16383;
const MAX=6*1024*1024;

class Assembly {
  constructor() { this.parts=[]; this.size=0; }
  accept(packet) {
    if(!Buffer.isBuffer(packet) || packet.length<2 || packet.length>CHUNK+1 || packet[0]>1 ||
       (packet[0]===1 && packet.length!==CHUNK+1) || this.size+packet.length-1>MAX)
      throw Error("直连分片无效");
    this.parts.push(packet.subarray(1));
    this.size+=packet.length-1;
    if(packet[0]) return;
    const result=Buffer.concat(this.parts,this.size);
    this.parts=[]; this.size=0;
    return result;
  }
}

class Direct {
  constructor(signal,receive,lost) {
    const {PeerConnection}=require("@node-datachannel/win32-x64-msvc");
    const pc=this.pc=new PeerConnection("LearnHarness",{
      iceServers:["stun:stun.cloudflare.com:3478"],enableIceTcp:false
    });
    const guard=fn=>(...args)=>{
      if(this.pc!==pc) return;
      try {fn(...args);} catch {lost();}
    };
    this.candidates=[];
    pc.onLocalDescription(guard((sdp,type)=>{
      if(type==="offer") signal({offer:sdp});
    }));
    pc.onLocalCandidate(guard((candidate,mid)=>signal({candidate,mid})));
    pc.onStateChange(guard(state=>{
      if(["failed","disconnected","closed"].includes(state)) lost();
    }));
    const channel=this.channel=pc.createDataChannel("lhpad/1");
    const assembly=new Assembly();
    channel.onClosed(guard(lost));
    channel.onError(guard(lost));
    channel.onMessage(guard(bytes=>{
      const message=assembly.accept(bytes);
      if(message) receive(message);
    }));
    this.deadline=setTimeout(guard(lost),18000);
  }
  signal(value) {
    if(value.answer && !this.answered) {
      this.pc.setRemoteDescription(value.answer,"answer");
      this.answered=true;
      for(const c of this.candidates) this.pc.addRemoteCandidate(c.candidate,c.mid);
      this.candidates=[];
    } else if(value.candidate && !/\btyp relay\b/.test(value.candidate)) {
      if(this.answered) this.pc.addRemoteCandidate(value.candidate,value.mid);
      else if(this.candidates.length<128) this.candidates.push(value);
    }
  }
  connected() {
    const pair=this.pc.getSelectedCandidatePair();
    if(!pair || [pair.local,pair.remote].some(c=>c.type==="relay")) throw Error("直连路径无效");
    clearTimeout(this.deadline);
    return [pair.local,pair.remote].every(c=>c.address.includes(":")) ? "IPv6" :
      pair.local.type==="host" && pair.remote.type==="host" ? "本地" : "UDP";
  }
  send(data) {
    if(!this.channel.isOpen() || data.length>1200000 || this.channel.bufferedAmount()>2*1024*1024)
      throw Error("直连暂不可用");
    for(let at=0;at<data.length;at+=CHUNK) {
      const part=data.subarray(at,at+CHUNK);
      // libdatachannel queues the message when send returns false.
      this.channel.sendMessageBinary(Buffer.concat([Buffer.from([+(at+part.length<data.length)]),part]));
    }
  }
  close() {
    clearTimeout(this.deadline);
    const pc=this.pc;
    this.pc=null;
    this.channel.close();
    pc?.close();
  }
}
module.exports={Direct,Assembly};

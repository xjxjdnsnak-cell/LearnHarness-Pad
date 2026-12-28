const {randomUUID}=require("node:crypto");
const {examId,keyOf}=require("./exam-sessions.cjs");

const validAttempt=id=>typeof id==="string" && /^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(id);
function page(s,q,grant,run,known) {
  const info={op:"sync",owner:s.owner,known,identity:q.identity,prompt:q.prompt,rows:q.rows,
    course:{pass:grant.id,id:s.id,runToken:run.token}};
  if(q.submitted)return {...info,feedback:q.feedback};
  const offer={token:q.token,confidence:q.confidence};
  if(q.options.length)info.choices={...offer,size:q.options.length,multi:q.meta.form==="multiple",
    selected:q.selected,ready:!s.busy && !!q.selected.length};
  else info.writing={...offer,text:q.written,kind:"text",ready:!s.busy};
  return info;
}

// Uses the existing Pad sync/read contract. An updated pen preview alone is
// never proof that the submitted full-resolution page matched the attempt.
class ExamLink {
  constructor(sessions,send,receipts) {
    this.sessions=sessions;this.send=send;this.receipts=receipts;
  }
  async end(usb) {
    if(this.owner) {
      const owner=this.owner;
      this.owner=this.key=this.version=undefined;
      await this.send({op:"end",owner},usb);
    }
  }
  async sync(classroom,index,grant) {
    const {run}=classroom;
    if(!examId(run?.id))return;
    const s=this.sessions.records.get(run.id);
    const q=s?.history.at(-1);
    if(!q || !this.sessions.allowed(s,grant,index))return;
    const key=keyOf(q);
    const valid=()=>classroom.run===run && s.history.at(-1)===q && classroom.state?.id===grant.id &&
      this.sessions.allowed(s,grant,index);
    this.owner=s.owner;
    const frame=await this.send(page(s,q,grant,run,this.key===key?this.version:""),grant.usb);
    if(!valid() || frame.key!==key)return;
    this.key=key;this.version=frame.version;
    if(q.submitted) {
      if(q.receipt && !await this.receipts.latest(key,q.receipt.id))await this.receipts.record(key,q.receipt);
      if(!s.busy && frame.advance && frame.advance===q.feedback?.next) {
        try {this.sessions.command(s,{kind:"next"},grant,index);}
        catch {this.sessions.failed(s,"资料已变化，未继续出题。请重新选择考试资料。");}
      }
      return;
    }
    const action=q.options.length?frame.tap:frame.write;
    if(!action)return;
    if(validAttempt(action.attempt)) {
      const receipt={id:action.attempt,count:action.count,version:action.version,state:"accepted"};
      if(await this.receipts.latest(key,receipt.id))return;
      const unsent=()=>this.receipts.record(key,{...receipt,state:"unsent"});
      if(action.token!==q.token || s.busy || frame.version!==receipt.version || frame.count!==receipt.count ||
        (q.options.length ? action.index!==-1 || !q.selected.length :
          !action.submit || action.text!==q.written || !q.written.trim() && !frame.count))return unsent();
      let exact;
      try {
        exact=await this.send({op:"read",owner:s.owner,identity:q.identity,known:"",
          course:{id:s.id,pass:grant.id,runToken:run.token}},grant.usb);
      } catch {return unsent();}
      if(!valid() || exact.key!==key || exact.version!==receipt.version || exact.count!==receipt.count ||
         exact.count && !exact.png)return unsent();
      this.sessions.answer(s,q,receipt,exact);
      return this.receipts.record(key,receipt);
    }
    if(action.token!==q.token || s.busy)return;
    if([0,30,50,70,90,100].includes(action.confidence))q.confidence=action.confidence;
    else if(q.options.length) {
      const i=action.index;
      if(!Number.isInteger(i) || i<0 || i>=q.options.length)return;
      if(q.meta.form==="multiple")q.selected=q.selected.includes(i)?q.selected.filter(j=>j!==i):[...q.selected,i].sort((a,b)=>a-b);
      else q.selected=[i];
    } else if(!action.submit && typeof action.text==="string" && action.text.length<=16000)q.written=action.text;
    else return;
    q.token=randomUUID();
    this.sessions.save(s);
  }
}
module.exports={ExamLink,page};

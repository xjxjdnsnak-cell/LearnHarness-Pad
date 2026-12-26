const {randomUUID}=require("node:crypto");

// A background transfer borrows at most ONE bounded slice of the normal poll.
// It never occupies a second request on the single-flight connection and never
// holds a submission while the tablet renders a large notebook page.
const CHUNK=16*1024;
const LIMIT=8*1024*1024;
const stale=()=>new Error("已暂停后台笔记同步");
class IdleNotes {
  constructor(notes) {
    this.notes=notes;
    this.due=0;
  }
  cancel() {
    const job=this.job;
    this.job=undefined;
    this.eligible=false;
    this.due=0;
    job?.reject?.(stale());
    return this.running;
  }
  before(msg,usb) {
    const scope=[msg.owner,msg.key,usb].join("/");
    if(this.scope!==scope) {
      this.cancel();
      this.scope=scope;
    }
    const job=this.job;
    if(!job?.payload)return;
    // Retain a partial response across a brief writing burst, even while
    // the next stable version is being acknowledged.
    if(!this.eligible || msg.known!==this.version) { msg.bookHold=true;return; }
    const {id,payload,offset,read}=job;
    const chunk=payload.slice(offset,offset+CHUNK);
    msg.book={id,offset,read,chunk,last:offset+chunk.length===payload.length};
  }
  after(msg,reply,identity) {
    const piece=reply.book;
    delete reply.book;
    if(!reply.bookV1 || reply.shareNotes!==true) { this.cancel();return; }
    this.version=reply.version;
    this.eligible=!!(reply.background && !reply.askBusy && !reply.write && !reply.tap &&
      !reply.advance && msg.known===reply.version);
    if(!this.eligible)return;
    const job=this.job;
    if(job && msg.book && piece && piece.id===job.id) {
      const {offset,chunk}=msg.book;
      if(piece.failed || piece.next!==offset+chunk.length) {
        job.reject(stale());
      } else {
        job.offset=piece.next;
        if(piece.chunk!=null) {
          if(piece.read!==job.read || typeof piece.chunk!=="string" || !piece.chunk.length ||
              piece.chunk.length>CHUNK || job.read+piece.chunk.length>LIMIT || job.offset!==job.payload.length) {
            job.reject(stale());
          } else {
            job.parts.push(piece.chunk);
            job.read+=piece.chunk.length;
            if(piece.last) {
              try { job.resolve(JSON.parse(Buffer.from(job.parts.join(""),"base64").toString("utf8"))); }
              catch {job.reject(stale());}
            }
          }
        }
      }
    }
    if(!this.running && (this.retry!==reply.retry || Date.now()>=this.due)) {
      this.retry=reply.retry;
      this.start(msg.owner,identity);
    }
    if(this.job)reply.bookPending=true;
  }
  start(owner,identity) {
    const job=this.job={id:randomUUID(),offset:0,read:0,parts:[]};
    const send=data=>new Promise((resolve,reject)=>{
      if(this.job!==job)return reject(stale());
      const payload=Buffer.from(JSON.stringify(data),"utf8").toString("base64");
      if(payload.length>LIMIT)return reject(stale());
      Object.assign(job,{payload,resolve,reject});
    });
    this.running=this.notes.run({op:"notes",owner,identity,background:true},send)
      .then(result=>{if(this.job===job)this.due=Date.now()+(result.pending || this.notes.confirm?300:5000);},
        ()=>{if(this.job===job)this.due=Date.now()+10000;})
      .finally(()=>{
        if(this.job===job)this.job=undefined;
        this.running=undefined;
      });
  }
}
module.exports={IdleNotes};

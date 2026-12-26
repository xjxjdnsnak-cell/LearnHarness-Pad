const {readFile, writeFile, rename, mkdir} = require("node:fs/promises");
const path = require("node:path");

const idPattern=/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/;
const keyPattern=/^[0-9a-f]{64}$/;
const valid = r => r && idPattern.test(r.id) && keyPattern.test(r.key) &&
  typeof r.version==="string" && r.version.length>0 && r.version.length<=80 &&
  Number.isSafeInteger(r.count) && r.count>=0 && ["accepted","unsent"].includes(r.state);

// One terminal result per attempt, never a queue of actions to replay.
// Only opaque identifiers, revision and stroke count leave the owning session.
class Receipts {
  constructor(directory) {
    this.directory=directory;
    this.file=directory && path.join(directory,"hand-ins.json");
    this.entries=new Map();
    this.tail=Promise.resolve();
  }
  async load() {
    if(!this.file) return;
    if(!this.loaded) this.loaded=readFile(this.file,"utf8").then(txt=>{
      const rows=JSON.parse(txt);
      if(!Array.isArray(rows) || rows.some(r=>!valid(r)))throw Error("提交记录不可用");
      for(const r of rows.slice(-128)) this.entries.set(r.id,r);
    }).catch(e=>{if(e.code!=="ENOENT")throw e});
    return this.loaded;
  }
  record(key,raw) {
    const {id,version,count,state}=raw;
    const row={key,id,version,count,state};
    if(!valid(row))throw Error("提交记录无效");
    const task=this.tail.then(async()=>{
      await this.load();
      const old=this.entries.get(id);
      if(old && (old.key!==key || old.version!==version || old.count!==count || old.state!==state))
        throw Error("提交记录不匹配");
      if(old && !this.dirty)return old;
      if(!old) this.entries.set(id,row);
      if(this.entries.size>128)this.entries.delete(this.entries.keys().next().value);
      if(this.file) {
        this.dirty=true;
        await mkdir(this.directory,{recursive:true});
        await writeFile(this.file+".tmp",JSON.stringify([...this.entries.values()]),{mode:0o600});
        await rename(this.file+".tmp",this.file);
        this.dirty=false;
      }
      return row;
    });
    this.tail=task.catch(()=>{});
    return task;
  }
  async latest(key,id) {
    await this.tail;
    await this.load();
    if(id) {
      const row=this.entries.get(id);
      return row?.key===key ? row : undefined;
    }
    return [...this.entries.values()].reverse().find(row=>row.key===key);
  }
}

module.exports={Receipts};

const {randomUUID}=require("node:crypto");
const fs=require("node:fs");
const path=require("node:path");

const base="local.learnharness.pad";
const packages={original:base,iroh:base+".iroh"};

// A random display code for matching the two screens. Authorization remains bound
// to the authenticated transport, never to this user-visible identifier.
class StudyDevice {
  constructor(directory) {
    this.file=directory && path.join(directory,"study-device.json");
    this.id=randomUUID();
    this.usbApp="auto";
    if(!this.file)return;
    try {
      const {id,usbApp}=JSON.parse(fs.readFileSync(this.file,"utf8"));
      if(!/^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/.test(id)) throw Error("电脑标识无效");
      this.id=id;
      this.choose(usbApp,false);
    } catch(error) {
      if(error.code!=="ENOENT") throw error;
      this.choose("auto");
    }
  }
  choose(value,persist=true) {
    if(!["auto","original","iroh"].includes(value))throw Error("请选择 USB 目标");
    if(persist && this.file) {
      fs.mkdirSync(path.dirname(this.file),{recursive:true});
      fs.writeFileSync(this.file+".tmp",JSON.stringify({id:this.id,usbApp:value}),{mode:0o600});
      fs.renameSync(this.file+".tmp",this.file);
    }
    this.usbApp=value;
  }
  async target(check) {
    if(this.usbApp!=="auto")return packages[this.usbApp];
    return await check(packages.iroh) ? packages.iroh : packages.original;
  }
  get info(){ return {station:this.id.slice(0,6).toUpperCase(),usbApp:this.usbApp}; }
}

function noteGrant(reply,legacy) {
  return reply?.shareNotes===true || (legacy && reply?.shareNotes===undefined && Array.isArray(reply?.index));
}
module.exports={StudyDevice,noteGrant};

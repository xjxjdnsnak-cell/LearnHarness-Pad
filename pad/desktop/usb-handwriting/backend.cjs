const { execFile } = require("node:child_process");
const { promisify } = require("node:util");
const { createHash } = require("node:crypto");
const { existsSync, readFileSync } = require("node:fs");
const { mkdir, readFile, writeFile, rename } = require("node:fs/promises");
const { Wireless } = require("./wireless.cjs");
const { Lan } = require("./lan.cjs");
const { Roam } = require("./roam.cjs");
const { Tutor } = require("./tutor.cjs");
const { ExamAI } = require("./exam-ai.cjs");
const { ExamPapers } = require("./exam-papers.cjs");
const { ExamSessions } = require("./exam-sessions.cjs");
const { ExamLink } = require("./exam-link.cjs");
const { PictureAsk } = require("./ask.cjs");
const { Notes } = require("./notes.cjs");
const { IdleNotes } = require("./idle-notes.cjs");
const { Receipts } = require("./receipts.cjs");
const { Classroom } = require("./classroom.cjs");
const { projectView } = require("../../../src/core/view.ts");
const { reviewBody } = require("./feedback.js");
const { demoPacket, deferDemoForFigure } = require("./demo-packet.cjs");
const path = require("node:path");
const net = require("node:net");

const run = promisify(execFile);
const { StudyDevice, noteGrant } = require("./study-device.cjs");
const offline = "请用 USB 连接已授权的平板，并在前台打开 Learn Harness Pad";
const uuid = /^[a-f0-9]{8}-(?:[a-f0-9]{4}-){3}[a-f0-9]{12}$/;

function pageKey(identity) {
  if (typeof identity !== "string" || !identity || identity.length>4096) throw new Error("题目标识无效");
  return createHash("sha256").update(identity).digest("hex");
}

// Store only the selected, normalized raster. Never resolve arbitrary input URLs or file paths.
function picture(src) {
  if (typeof src!=="string" || src.length>1000030 || !/^data:image\/(png|jpeg);base64,[a-z0-9+/]+=*$/i.test(src))
    throw new Error("题图格式或大小不支持");
  const bytes=Buffer.from(src.split(",")[1],"base64");
  if (!bytes.length || bytes.length>750000) throw new Error("题图过大，请裁剪后重试");
  return {src,id:createHash("sha256").update(bytes).digest("hex")};
}

function request(input) {
  if (!input || !uuid.test(input.owner) || !["sync","read","end","receipt"].includes(input.op))
    throw new Error("无效的平板连接请求");
  const { owner, op } = input;
  if (op === "end") return { owner, op };
  if (op === "receipt") return {owner,op,key:pageKey(input.identity)};
  const { identity, prompt, known } = input;
  if (typeof identity !== "string" || !identity || identity.length > 4096 ||
      typeof known !== "string" || known.length > 80 ||
      (op === "sync" && (typeof prompt !== "string" || !prompt.trim() || prompt.length > 16000)))
    throw new Error("题目过长或标识不完整");
  const confidence = offer => {
    if (offer.confidence===undefined) return {};
    if (![0,30,50,70,90,100].includes(offer.confidence)) throw Error("把握度无效");
    return {confidence:offer.confidence};
  };
  let choices;
  if (op==="sync" && input.choices) {
    const {token,size,multi,selected,ready}=input.choices;
    if (!uuid.test(token) || !Number.isInteger(size) || size<1 || size>26 ||
        typeof multi!=="boolean" || typeof ready!=="boolean" || !Array.isArray(selected) ||
        selected.length>(multi?size:1) || !selected.every(i=>Number.isInteger(i) && i>=0 && i<size))
      throw new Error("选项状态无效");
    choices={token,size,multi,selected,ready,...confidence(input.choices)};
  }
  const rows=input.rows;
  const withRows=op==="sync" && Array.isArray(rows) && rows.length>0 && rows.length<=26 &&
    (!choices || choices.size===rows.length) && rows.every((at,i)=>Number.isInteger(at) && at>=0 &&
      (!i || at>rows[i-1]+3) && (at===0 || prompt[at-1]==="\n") &&
      prompt.startsWith(String.fromCharCode(65+i)+". ",at));
  let writing;
  if(op==="sync" && input.writing) {
    const {token,text,kind,ready}=input.writing;
    if(!uuid.test(token) || !["text","thinking"].includes(kind) || typeof text!=="string" ||
       text.length>16000 || typeof ready!=="boolean") throw Error("答案状态无效");
    writing={token,text,kind,ready,...confidence(input.writing)};
  }
  let feedback;
  if (op==="sync" && input.feedback) {
    const {id,revision,phase,next,text}=input.feedback;
    if (!uuid.test(id) || !uuid.test(revision) || !["waiting","streaming","done","error","advancing"].includes(phase) ||
        (next!==undefined && !uuid.test(next)) || (text!==undefined && (typeof text!=="string" || text.length>48000)))
      throw new Error("反馈格式无效");
    const selected=input.feedback.selected;
    feedback={id,revision,phase,next,text,...(next && input.feedback.practice===true ? {practice:true}:{}),
      ...(typeof selected==="string" && /^[A-Z](?:、[A-Z]){0,25}$/.test(selected) ? {selected}:{})};
  }
  return { owner, op, launch: op === "sync" && input.launch === true,
    key: pageKey(identity), known, figureId:input.figureId || "",
    ...(op === "sync" && uuid.test(input.watch) ? {watch:input.watch} : {}),
    ...(op === "sync" ? { prompt,choices,feedback,writing,demo:demoPacket(input.demo),...(withRows ? {rows} : {}) } : {}) };
}

function exchange(link, message) {
  return new Promise((resolve, reject) => {
    const socket = net.createConnection(link.port, "127.0.0.1");
    const fail = () => { socket.destroy(); reject(new Error(offline)); };
    let buffer = "";
    socket.setTimeout(message.op==="notes" ? 20000 : 5000, fail);
    socket.on("connect", () => socket.write(JSON.stringify({ ...message, ticket: link.ticket }) + "\n"));
    socket.on("error", fail);
    socket.on("end", fail);
    socket.setEncoding("utf8");
    socket.on("data", part => {
      buffer += part;
      if (buffer.length > 6000000) return fail();
      if (!buffer.endsWith("\n")) return;
      socket.destroy();
      try { resolve(JSON.parse(buffer)); } catch { fail(); }
    });
  });
}

function activate(ctx) {
  const device = new StudyDevice(ctx.dataDirectory);
  const notes = new Notes(ctx);
  const idle = new IdleNotes(notes);
  const receipts = new Receipts(ctx.dataDirectory);
  let lookup;
  const tutor=new Tutor(ctx);
  const ai=new ExamAI(ctx,tutor);
  const papers=new ExamPapers(ctx,ai);
  const exams=new ExamSessions(papers,ai);
  const ask=new PictureAsk(ctx,tutor,(id,identity)=>exams.side(id,classroom.run?.id,identity));
  const pair = ctx.dataDirectory && path.join(ctx.dataDirectory,"wireless.json");
  const paired = pair && existsSync(pair);
  const lan=pair && new Lan(ctx.dataDirectory,ctx.events && (event=>ctx.events.emit("ink",event)));
  const roam=pair && new Roam(ctx.dataDirectory,ctx.events && (event=>ctx.events.emit("ink",event)));
  const ir=pair && new (require("./iroh.cjs").IrohHost)(ctx.dataDirectory,ctx.events && (event=>ctx.events.emit("ink",event)));
  const status=()=>({...device.info,...lan?.status(),...roam?.status(),auto:!!lan?.config.auto,
    paired:!!(paired || lan?.config.local || lan?.config.auto),wide:!!paired,...ir?.status()});
  let remote;
  const adb = [process.env.ANDROID_HOME, process.env.ANDROID_SDK_ROOT,
    process.env.LOCALAPPDATA && path.join(process.env.LOCALAPPDATA, "Android", "Sdk")]
    .filter(Boolean).map(dir => path.join(dir,"platform-tools", process.platform === "win32" ? "adb.exe" : "adb"))
    .find(file => path.isAbsolute(file) && existsSync(file)) || "adb";
  const call = async (...args) => (await run(adb,args,{ windowsHide: true, timeout: 5000, maxBuffer: 16384 })).stdout.trim();
  let link, serial, panelActive, disposed = false;
  let selected;
  async function figure(input) {
    const key=pageKey(input.identity);
    if (!ctx.dataDirectory && input.src===undefined) return {};
    const folder=path.join(ctx.dataDirectory,"figures");
    const file=path.join(folder,key+".json");
    let src=input.src;
    if (src===undefined) {
      try { src=JSON.parse(await readFile(file,"utf8")); }
      catch(error) { if (error.code!=="ENOENT") throw error; }
    }
    const image=src==null ? src : picture(src);
    if (input.src!==undefined) {
      await mkdir(folder,{recursive:true});
      await writeFile(file+".tmp",JSON.stringify(src));
      await rename(file+".tmp",file);
    }
    selected={key,image};
    return {image};
  }
  let queue = Promise.resolve();
  async function disconnect() {
    const old = link;
    link = undefined;
    if (old) await call("-s",old.serial,"forward","--remove","tcp:"+old.port).catch(() => {});
  }
  async function connect(launch) {
    const target = await call("-d","get-serialno");
    if (!target || target === "unknown" || (serial && serial !== target)) throw new Error(offline);
    const pkg=await device.target(async id=>{
      const installed=await call("-s",target,"shell","pm","list","packages",id);
      return installed.split(/\s+/).includes("package:"+id);
    });
    // Only a user-initiated opening may bring the app forward. Never steal focus on a retry.
    if (launch) await call("-s",target,"shell","am","start","-W","-n",pkg+"/local.learnharness.pad.MainActivity");
    const ticket = await call("-s",target,"shell","run-as",pkg,"cat","files/pad-link");
    if (!uuid.test(ticket) || disposed) throw new Error(offline);
    const port = Number(await call("-s",target,"forward","tcp:0","localabstract:lhpad-"+ticket));
    if (!Number.isInteger(port) || port < 1 || port > 65535) throw new Error(offline);
    serial = target;
    link = { serial, port, ticket, pkg };
  }
  async function transfer(message,usb,identity) {
    if (disposed) throw new Error("联动已退出");
    if (message.op==="sync") {
      idle.before(message,usb);
      message.handIn=true;
      const id=lookup?.key===message.key && lookup.owner===message.owner ? lookup.id : undefined;
      // A missing receipt cannot establish that a submission failed.
      message.result=await receipts.latest(message.key,id).catch(()=>undefined);
    }
    if (message.course || ["sync","notes","standby","access","learn"].includes(message.op)) {
      message.station=device.id;
      message.hostVersion="0.24";
    }
    if(message.op==="end" || message.op==="standby")idle.cancel();
    if (message.op==="end" && ask.owner===message.owner) ask.clear();
    const offer=ask.offer(message);
    if (offer) message.ask=offer;
    if (message.figureId) {
      if (selected?.key!==message.key || selected.image?.id!==message.figureId)
        throw new Error("题图已更换，请重新打开手写侧栏");
      if (message.op==="sync") message.figure=selected.image.src.split(",")[1];
    }
    let reply;
    if(ir?.cfg.enabled && !usb) {
      if(link) await disconnect();
      reply=await ir.exchange(message);
    } else if(lan?.config.auto && !usb) {
      if(link) await disconnect();
      reply=await roam.exchange(message);
    } else if(lan?.config.local && !usb) {
      if(link) await disconnect();
      remote?.close();
      remote=undefined;
      if(message.op==="end" && !lan.channel) return {ended:true};
      reply=await lan.exchange(message);
    } else if (paired && !usb) {
      if (link) await disconnect();
      remote ??= new Wireless(JSON.parse(readFileSync(pair,"utf8")),
        ctx.events && (event => ctx.events.emit("ink",event)));
      try { reply = await remote.exchange(message); }
      finally { if (message.op==="end") { remote.close();remote=undefined;serial=undefined; } }
    } else {
      remote?.close();
      remote=undefined;
      if (message.op === "end" && !link) { serial = undefined; return { ended: true }; }
      try {
        if (!link) await connect(message.launch);
        if (disposed) throw new Error(offline);
        if(message.probe && link.pkg!=="local.learnharness.pad")message.op="access";
        if (link.figureId===message.figureId) delete message.figure;
        deferDemoForFigure(message);
        reply = await exchange(link,message);
        if (message.op==="notes") link.figureId=undefined;
        if (message.op==="sync") link.figureId=reply.error ? undefined : reply.figureId;
      } catch {
        await disconnect();
        throw new Error(offline);
      } finally {
        if (message.op === "end") { await disconnect(); serial = undefined; }
      }
    }
    if (reply.error) throw new Error(String(reply.error));
    if (message.op==="notes" || message.op==="standby" || message.op==="access" || message.op==="learn") return reply;
    if (message.op==="receipt") return {ended:true};
    if (reply.roles) {
      const {draft,final,discarded}=reply.roles;
      if (![draft,final,discarded].every(n=>Number.isSafeInteger(n) && n>=0) ||
          draft+final+discarded!==reply.count)
        throw new Error("手写分类与笔数不一致，请重新同步");
    }
    if (message.op!=="end" && (reply.figureId||"")!==message.figureId)
      throw new Error("题图未同步，请检查平板版本并重试");
    if (message.op !== "end" && (reply.key !== message.key || !Number.isSafeInteger(reply.count) ||
        reply.count < 0 || typeof reply.version !== "string" || !reply.version ||
        (reply.count && message.known !== reply.version && !(message.op==="sync" && reply.svg) &&
          !/^iVBORw0KGgo[A-Za-z0-9+/=]+$/.test(reply.png))))
      throw new Error("手写稿不完整，请重新连接");
    if (offer && !disposed) {
      reply.askBusy=ask.receive(reply.ask,identity,message.prompt);
      delete reply.ask;
    }
    if(message.op==="sync" && !disposed) {
      lookup=uuid.test(reply.checkId) ? {owner:message.owner,key:message.key,id:reply.checkId} : undefined;
      delete reply.checkId;
      idle.after(message,reply,identity);
    }
    return reply;
  }
  // A classroom grant pins exactly one authenticated transport. Never fall
  // back to a cable or start a public route on a local-only grant.
  async function classroomRoute(usb) {
    if(usb) {
      if(!link)await connect(false);
      return {id:pageKey("usb/"+link.serial+"/"+link.pkg),connection:link};
    }
    const mode=ir?.cfg.enabled ? "iroh" : lan?.config.auto ? "roam" : lan?.config.local ? "lan" : paired ? "wide" : "";
    const key=mode==="iroh"?ir.cfg.peer:mode==="roam"?roam.near.config.device?.token:
      mode==="lan"?lan.config.device?.token:mode==="wide"?JSON.parse(readFileSync(pair,"utf8")).key:null;
    if(!key)throw Error("请先完成无线配对，或选择 USB");
    const id=pageKey(mode+"/"+key);
    if(classroom.state && classroom.state.route!==id)throw Error("学习设备已变更，请重新授权");
    if(mode==="iroh")void ir.start().catch(()=>{});
    if(mode==="lan")await lan.start();
    if(mode==="roam")await roam.start();
    const ch=mode==="iroh"?ir.channel:mode==="lan"?lan.channel:mode==="roam"?
      (roam.near.channel?.session?roam.near.channel:roam.remote):remote;
    return {id,connection:ch?.session};
  }
  const classroom=new Classroom(ctx,device,{route:classroomRoute,send:transfer,projectView,reviewBody,
    exam:new ExamLink(exams,(input,usb)=>transfer({...request(input),course:input.course},usb,input.identity),receipts),
    receipt:(key,id)=>receipts.latest(key,id)});
  const unregister = ctx.handle("exchange", async input => {
    if (input?.op==="teaching") return tutor.settings(input);
    if (input?.op==="papers") {
      const result=papers.settings(input,classroom.state);
      if(input.action==="publish" || input.action==="remove") {
        classroom.cached=undefined;
        if(input.action==="publish" && !input.enabled) {
          for(const [id,job] of exams.jobs)if(exams.records.get(id)?.config.set===input.set)job.ctrl.abort();
        }
      }
      return result;
    }
    if (input?.op==="panelReview") {
      // A closed overflow menu has no live view reader. Project only the
      // accepted occurrence's public reply. Never return a saved chat.
      const [session,type,messageId,contentIndex,toolCallId,toolName]=JSON.parse(input.identity);
      if (!["answer","thinking","plugin-question-answer","plugin-problem-submission"].includes(type) ||
          typeof session!=="string" || !messageId || !Number.isInteger(contentIndex) || !toolCallId || !toolName) return {};
      const chat=ctx.learning?.getSession(session);
      if (!chat || chat.id!==session) return {};
      const practice=type==="thinking" || type==="plugin-problem-submission";
      const review={occurrence:{messageId,contentIndex,toolCallId,toolName},practice,
        problemId:input.problemId,before:new Set(input.before)};
      const text=reviewBody({transcript:projectView(chat.messages)},review);
      return text ? {text} : {};
    }
    // A host acceptance is authoritative even if the viewer has just closed.
    // Journal it before any network wait. The next sync carries the same result.
    let result;
    if(input?.op==="receipt" && input.result) {
      result=await receipts.record(pageKey(input.identity),input.result);
      if(input.offline || disposed)return {ended:true};
    }
    const next = queue.then(async () => {
      if(input?.op==="classroom") {
        if(input.action==="permit" || input.action==="settle")return classroom.settle(input);
        const was=classroom.state||classroom.pending;
        const state=await (input.action==="poll"?classroom.poll(input):classroom.configure(input));
        if(was && !state.enabled && !panelActive) {
          if(was.usb){await disconnect();serial=undefined;}
          else {ir?.stop();lan?.stop();roam?.stop();remote?.close();remote=undefined;}
        }
        return state;
      }
      if(input?.course) {
        const {id}=input.course;
        const usb=input.usb===true;
        if(usb!==classroom.state?.usb || input.identity && JSON.parse(input.identity)[0]!==id)
          throw Error("课程不匹配");
        const route=await classroomRoute(usb);
        classroom.checkPanel(input.course,route.connection);
      }
      if(input?.op==="sync" || input?.op==="standby")panelActive=input.owner;
      if(input?.op==="end" && input.owner===panelActive)panelActive=undefined;
      if(result) return transfer({...request(input),result},input.usb===true,input.identity);
      if(input?.op==="status") {
        if(input.usbOnly)return status();
        if(ir?.cfg.enabled) void ir.start().catch(()=>{});
        else if(lan?.config.auto && roam.paired) await roam.start();
        else if(lan?.config.local && lan.config.device) await lan.start();
        return status();
      }
      if(input?.op==="lan" && lan) {
        if(input.action!=="poll")idle.cancel();
        switch(input.action) {
          case "usbApp":
            device.choose(input.value);
            await disconnect();
            break;
          case "irohInvite": {
            lan.cancel();roam.cancel();
            const qr=await ir.invite();
            return {...status(),qr};
          }
          case "irohOn":
            ir.mode(true);
            lan.stop();roam.stop();remote?.close();remote=undefined;
            await ir.start();
            break;
          case "irohOff":
          case "irohForget":
            ir.mode(false,input.action==="irohForget");
            break;
          case "cross": {
            lan.cancel();
            const qr=await roam.invite(input.url);
            return {...status(),qr};
          }
          case "invite":
            roam.stop();
            if(lan.config.auto) lan.save({...lan.config,auto:false});
            remote?.close();remote=undefined;
            if(link) await disconnect();
            return {...status(),...await lan.inviteCode(),paired:true};
          case "confirm":
            if(ir.invitation){
              ir.confirm(input.code);
              lan.stop();roam.stop();remote?.close();remote=undefined;
              break;
            }
            if(!roam.offer){lan.confirm(input.code);break;}
            await roam.confirm(input.code);
            lan.stop();
            remote?.close();remote=undefined;
            lan.save({...lan.config,auto:true,local:false});
            break;
          case "cancel": ir.cancel(); lan.cancel();roam.cancel();break;
          case "auto":
            if(!roam.paired) throw Error("请先扫码配对");
            lan.stop();
            remote?.close();remote=undefined;
            lan.save({...lan.config,auto:true,local:false});
            await roam.start();
            break;
          case "forgetAuto":
            roam.forget();
            if(lan.config.auto)lan.save({...lan.config,auto:false,local:true});
            break;
          case "forget":
            lan.stop();
            lan.save(lan.config.auto?{auto:true}:{local:true});
            break;
          case "mode":
            if(input.local ? !lan.config.device : !paired) throw Error("此方式尚未配对");
            remote?.close();remote=undefined;
            lan.stop();
            roam.stop();
            lan.save({...lan.config,auto:false,local:!!input.local});
            if(input.local) await lan.start();
            break;
          case "poll": break;
          default: throw Error("不支持的配对操作");
        }
        return status();
      }
      if(input?.op==="standby" && uuid.test(input.owner)) {
        return transfer({op:"standby",owner:input.owner,course:input.course,demo:demoPacket(input.demo),
          openCheck:uuid.test(input.openCheck)?input.openCheck:undefined},input.usb===true);
      }
      if (["notes","note","library","saveNote","searchNotes"].includes(input?.op)) {
        await idle.cancel();
        if(input.op==="notes") {
          if(!uuid.test(input.owner))throw Error("笔记连接无效");
          const usb=input.usb===true;
          const cable=usb || !paired && !lan?.config.local && !lan?.config.auto && !ir?.cfg.enabled;
          const restricted=!cable && (ir?.cfg.enabled ? ir.cfg.requireAccess : lan?.config.auto ?
            roam.near.config.requireAccess : lan?.config.local && lan.config.requireAccess);
          // Old clients treat "notes" as a request for the entire index. New
          // pairings must never send that request until permission is known.
          const probe=await transfer({op:restricted?"access":"notes",probe:true,owner:input.owner,launch:!!input.launch},usb);
          const legacy=cable ? link?.pkg==="local.learnharness.pad" : !restricted;
          if(!noteGrant(probe,legacy))
            throw Error("仅做题 · 如需同步，请在平板「连接电脑」允许项目笔记");
        }
        return notes.run(input,message=>transfer(message,input.usb===true));
      }
      if(input?.op==="end" && input.panelClosed) {
        try {return await transfer(request(input),input.usb===true,input.identity);}
          finally {if(!classroom.enabled || classroom.state?.usb){ir?.stop();lan?.stop();roam?.stop();}}
      }
      return input?.op==="figure" ? figure(input) : transfer({...request(input),...(input.course?{course:input.course}:{})},input.usb===true,input.identity);
    });
    queue = next.catch(() => { idle.cancel(); });
    return next;
  });
  return () => { disposed = true; papers.job?.abort.abort(); exams.cancel(); tutor.remove?.(); ask.clear(); unregister(); return Promise.all([queue,receipts.tail,idle.cancel(),papers.job?.task,...[...exams.jobs.values()].map(j=>j.task)]).then(()=>{ir?.stop();lan?.stop();roam?.stop();remote?.close();return disconnect();}); };
}

module.exports = { activate };

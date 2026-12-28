import {examSettings} from "./exam-settings.js";
// Only the trusted desktop settings surface can select exam documents.
const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms));
const chatPath=id=>"/chat/"+encodeURIComponent(id);

export function draftPresent(doc) {
  if(doc.querySelector('[role=dialog][aria-modal=true],dialog[open],[data-attachment-composer] [data-attachment-id],[data-attachment-composer] img,[data-attachment-composer] [aria-label*="移除"]'))return true;
  return [...doc.querySelectorAll('[contenteditable="true"], textarea, input[type="text"], input[type=file]')]
    .some(el=>!el.closest(".lh-usb-panel") && (el.files?.length || (el.value??el.textContent??"").trim()));
}

function configuration(root,signal,call,wake,documents) {
  const doc=root.ownerDocument;
  const add=(tag,parent,text="")=>{
    const el=doc.createElement(tag);
    el.textContent=text;
    parent.append(el);
    return el;
  };
  const wrap=add("section",root);
  wrap.className="lh-course-config";
  const prefs=add("details",wrap);
  add("summary",prefs,"我的讲解偏好");
  add("p",prefs,"仅保存在本机。偏好会发给所选教学模型，适用于主课、练习讲评和圈选追问。临时要求可以直接在提问里说。");
  const input=add("textarea",prefs);
  input.rows=6; input.maxLength=1800; input.setAttribute("aria-label","讲解偏好");
  const save=add("button",prefs,"保存偏好"),restore=add("button",prefs,"填入默认值");
  const hint=add("p",prefs);
  hint.setAttribute("aria-live","polite");
  async function preferences(action) {
    save.disabled=restore.disabled=input.disabled=true;
    try {
      const value=await call({op:"teaching",action,text:input.value});
      input.value=value.text;
      restore.onclick=()=>{input.value=value.defaults;hint.textContent="保存后生效";};
      hint.textContent=value.unreadable?"旧设置无法读取，暂用默认值":action==="save"?"已保存。新请求会使用这份偏好。":"";
    } catch {hint.textContent="无法读取或保存，请检查内容和电脑插件版本。";}
    finally {save.disabled=restore.disabled=input.disabled=false;}
  }
  save.onclick=()=>void preferences("save");
  void preferences("get");
  const refreshPapers=examSettings(wrap,signal,call,documents);
  add("h2",wrap,"平板独立学习");
  add("p",wrap,"首次配对后，在这里单独授权。日常让电脑保持唤醒，打开 LearnHarness 并停在首页即可。");
  const status=add("p",wrap);
  status.setAttribute("role","status");
  const form=add("div",wrap);
  let key="",timer,running=false,queued;
  const action=(text,cb,primary=false)=>{
    const el=add("button",form,text);
    el.type="button";
    if(primary)el.className="primary";
    el.onclick=()=>void cb(el);
    return el;
  };
  const tick=(label,checked=false)=>{
    const line=add("label",form);
    const el=add("input",line);
    el.type="checkbox";el.checked=checked;
    add("span",line,label);
    return el;
  };
  async function show(request={action:"settings"}) {
    if(signal.aborted)return;
    if(running) {
      if(request.action!=="settings")queued=request;
      return;
    }
    clearTimeout(timer);running=true;
    try {
      let s=await call(request);
      if(request.action!=="settings") {
        wake(s.enabled);
        if(request.action==="confirm" || request.action==="disable")refreshPapers();
        s=await call({action:"settings"});
      }
      if(signal.aborted)return;
      status.textContent="此电脑 "+s.station+"  ·  "+(s.authorized ?
        (s.online?"已连接":"等待平板")+"  ·  "+(s.usb?"USB":"当前无线配对")+"  ·  平板 "+s.code :
        s.waiting ? (s.code?"请核对平板上显示的编号  "+s.code:"请在平板打开「学习」，确认授权。两分钟内有效。") :
        s.unreadable?"授权记录不可用，请重新授权":"未授权 · 仅保留原有联动");
      const next=JSON.stringify([s.authorized,s.waiting,s.code,s.choices]);
      if(next===key)return;
      key=next;
      form.replaceChildren();
      if(s.authorized) {
        const names=s.choices.filter(f=>s.roots.includes(f.id)).map(f=>f.name);
        add("p",form,"允许发起学习并使用电脑的教学模型。可读范围包括平板新建的会话"+
          (s.unfiled?"、未分类历史":"")+(names.length?"、"+names.join("、")+"（含子文件夹）":"")+"。笔记同步权限独立。");
        action("撤销独立学习权限",()=>show({action:"disable"}));
      } else if(s.waiting) {
        if(s.code)action("编号一致，开启独立学习",()=>show({action:"confirm",code:s.code}),true);
        action("取消授权",()=>show({action:"disable"}));
      } else {
        add("h3",form,"可浏览与续学的范围");
        add("p",form,"默认只允许平板新建的无文件夹会话。勾选项目后，该项目及下级目录的学习记录也可在平板查阅。");
        const folders=s.choices.map(f=>[f.id,tick(f.name)]);
        const unfiled=tick("未分类的既有会话");
        add("h3",form,"连接方式与模型使用");
        const usb=tick("仅用 USB 授权（不勾选则沿用当前无线配对）");
        add("p",form,"项目勾选只限制本插件的浏览和续学范围。教学模型仍沿用电脑原有的文件与历史检索权限，请先检查模型工具设置。仅授权本人使用的设备。");
        const consent=tick("允许这台平板在以上范围创建、续学和发起教学模型调用，可能消耗额度。");
        const invite=action("向平板发起授权",()=>show({action:"invite",consent:consent.checked,
          usb:usb.checked,roots:folders.filter(([,box])=>box.checked).map(([id])=>id),unfiled:unfiled.checked}),true);
        invite.disabled=true;
        consent.onchange=()=>{invite.disabled=!consent.checked;};
      }
    } catch { status.textContent="未完成。请确认平板已连接并打开应用，再重新授权。"; }
    finally {
      running=false;
      if(queued) {const next=queued;queued=undefined;void show(next);}
      else if(!signal.aborted)timer=setTimeout(()=>void show(),1700);
    }
  }
  void show();
  return ()=>{clearTimeout(timer);wrap.remove();};
}

async function post(url,body) {
  return fetch("/api/"+url,{method:"POST",headers:{"content-type":"application/json"},body:JSON.stringify(body)});
}

export async function nativeTurn(job,api) {
  const {safe,permit,navigate,home,path}=api;
  if(!safe())return "blocked";
  // Both the home page and our classroom can be idle. A *change* from
  // either one to the other during this operation still belongs to the user.
  let expected=path();
  const unchanged=()=>safe() && path()===expected;
  let id=job.course;
  if(job.kind==="create") {
    const made=await post("chats",{title:job.text.split(/\r?\n/,1)[0].slice(0,120),kind:job.mode,
      ...(job.topic?{graphContext:{propositions:[job.topic.pick]}}:{})});
    if(!made.ok)return "rejected";
    id=(await made.json()).id;
    if(!id)return "unknown";
    if(job.folder) {
      const moved=await post("graph/sources",{action:"move",kind:"source",id,parentId:job.folder});
      if(!moved.ok)return "folder";
    }
  }
  if(!unchanged())return "switched";
  // Remount an already open session so the native run subscription can attach
  // to this new accepted turn. Never write into a user's composer.
  if(job.kind==="request" && expected===chatPath(id)) {
    home();
    for(let n=0;n<50 && path()===expected;n++)await delay(50);
    expected="/";
    if(!unchanged())return "switched";
  }
  // Recheck the live route, grant, device and native session revision after
  // any asynchronous navigation, immediately before the actual operation.
  await permit(id);
  if(!unchanged())return "switched";
  if(job.kind==="end" || job.kind==="pause") {
    home();
    return "ok";
  }
  if(job.kind==="resume") {
    navigate(id);
    return "ok";
  }
  const response=await post("chat",{chatId:id,input:{type:"text",text:job.text}});
  if(!response.ok)return response.status===503?"unconfigured":response.status===409?"busy":"rejected";
  // Stream consumption is deliberately independent of the route lifetime.
  void response.body?.pipeTo(new WritableStream({write(){}})).catch(()=>{});
  if(!unchanged())return "unknown";
  navigate(id);
  return "ok";
}

export function studyWindow(ctx,ui) {
  if(!ctx.registerSettings || !ctx.app?.pathname || typeof document==="undefined")return ()=>{};
  const viewer=crypto.randomUUID();
  const call=payload=>ctx.call("exchange",{op:"classroom",viewer,...payload});
  let timer,active=false,disposed=false,busy=false,model=false,checked=0,owned=null;
  const path=()=>ctx.app.pathname();
  const matches=()=>path()==="/" || !!owned && path()===chatPath(owned);
  const safe=()=>!disposed && !ctx.signal?.aborted && matches() && !draftPresent(document) && !ui.busy();
  const schedule=(wait=300)=>{
    clearTimeout(timer);
    if(!disposed && active)timer=setTimeout(tick,wait);
  };
  const wake=value=>{
    active=value;
    if(!active){ui.detach();owned=null;}
    schedule(0);
  };
  const remove=ctx.registerSettings((root,signal)=>configuration(root,signal,call,wake,ctx.documents));
  const navigate=id=>{
    if(owned!==id)ui.detach();
    owned=id;
    if(path()!==chatPath(id))ctx.app.openSession(id);
  };
  const home=()=>{
    ui.detach();
    if(path()!=="/")ctx.app.openHome();
  };
  async function tick() {
    if(disposed || !active || busy)return;
    busy=true;
    let wait=660;
    try {
      if(Date.now()-checked>15000) {
        checked=Date.now();
        const response=await fetch("/api/settings",{cache:"no-store"});
        model=response.ok && !!(await response.json()).settings?.models?.strong?.model;
      }
      const before=path();
      const live=owned && before===chatPath(owned)?ui.live(owned):undefined;
      const s=await call({action:"poll",blocked:!safe(),model,live});
      if(disposed || !active)return;
      if(!s.enabled){wake(false);return;}
      if(s.elsewhere || !s.online) {
        if(!s.authorized || s.elsewhere)ui.detach();
        wait=s.waiting?650:1600;
        return;
      }
      const job=s.job;
      if(s.exam) {
        ui.detach();
        wait=180;
      } else if(job) {
        let result="unknown";
        try {
          result=before!==path() ? "switched" : await nativeTurn(job,{safe,navigate,home,path,permit:async created=>{
            const p=await call({action:"permit",id:job.id,created});
            if(!p.ok)throw Error("学习请求已失效");
          }});
        } catch {}
        const settled=await call({action:"settle",id:job.id,result});
        if(!settled.run)owned=null;
        wait=90;
      } else if(s.run && s.run===owned && path()===chatPath(owned)) {
        ui.attach(owned,s.pass,s.usb,s.runToken,()=>{
          void call({action:"release",runToken:s.runToken}).catch(()=>{});
        });
      } else if(!s.run || s.run!==owned || !matches())ui.detach();
    } catch {wait=1800;}
    finally {busy=false;schedule(wait);}
  }
  // Runs at plugin activation, including cold boot on the home page.
  // No grant -> no transport, directory listing, native history or model reads.
  const init=()=>void call({action:"info"}).then(s=>{if(!disposed)wake(s.enabled);})
    .catch(()=>{if(!disposed)timer=setTimeout(init,4000);});
  init();
  return ()=>{disposed=true;clearTimeout(timer);remove();};
}

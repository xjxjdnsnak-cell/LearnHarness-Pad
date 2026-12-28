// Keep note editing out of the host's submission and AI channels.
import { connectionLabel } from "./pairing.js";

import {label} from "./note-label.cjs";

export function notebook(add,panel,header,begin) {
  const open=add("button",header,"项目笔记");
  const dialog=add("dialog",panel);
  dialog.className="lh-book";
  dialog.setAttribute("aria-label","项目笔记");
  const top=add("header",dialog);
  add("strong",top,"项目笔记");
  const status=add("small",top);
  const mode=add("button",top);
  const close=add("button",top,"返回做题");
  const body=add("section",dialog);
  const nav=add("aside",body);
  const create=add("button",nav,"＋ 新建笔记");
  create.className="primary";
  const filter=add("select",nav);
  filter.setAttribute("aria-label","笔记范围");
  for(const [id,text] of [["all","最近编辑"],["favorite","我的收藏"],["trash","回收站"]])
    add("option",filter,text).value=id;
  filter.options[0].selected=true;
  const projects=add("select",nav);
  projects.setAttribute("aria-label","电脑项目");
  const search=add("input",nav);
  search.type="search";
  search.placeholder="搜索项目、标题、标签、正文、题干或讲解";
  search.setAttribute("aria-label",search.placeholder);
  const list=add("nav",nav);
  const page=add("article",body);
  let session,timer,data,selected,shown,reader,ticket=0;
  let conflictUntil=0,searchTicket=0,typing;
  let editing=false,saving=false;
  function markdown(text,parent=page) {
    const slot=add("div",parent);
    try { session.markdown(slot,text,reader.signal); }
    catch { slot.style.whiteSpace="pre-wrap";slot.textContent=text; }
  }
  function lock(value) {
    editing=value;
    nav.inert=value;
    close.disabled=mode.disabled=value;
    if(value) ticket++;
  }
  async function save(n,fields) {
    if(saving) return;
    const current=session;
    saving=true;
    const buttons=page.querySelectorAll("button");
    for(const button of buttons) button.disabled=true;
    try {
      const next=await current.call({op:"saveNote",uid:n?.uid,version:n?.version,fields,
        before:n && editable(n)});
      if(current!==session) return;
      lock(false);
      selected=next.saved;
      shown=null;
      if(n?.trash!==fields.trash || !n) filter.options[0].selected=true;
      search.value="";
      if(projects.value!==fields.project) projects.options[0].selected=true;
      display(next);
      status.textContent="已存电脑 · 等待同步";
      clearTimeout(timer);
      timer=setTimeout(()=>sync(current),0);
    } catch(e) {
      status.textContent=e.message;
    } finally {
      saving=false;
      for(const button of buttons) button.disabled=false;
    }
  }
  function editable(n) {
    return {title:n.title,project:n.project,tags:n.tags,favorite:!!n.favorite,trash:!!n.trash,body:n.body||""};
  }
  function edit(n) {
    if(!data || saving) return;
    lock(true);
    reader?.abort();
    reader=new AbortController();
    page.replaceChildren();
    page.scrollTop=0;
    status.textContent="编辑中 · 保存后同步";
    add("h2",page,n?"编辑笔记":"新建笔记");
    const form=add("form",page);
    function field(text,tag,value,limit) {
      const label=add("label",form,text);
      const input=add(tag,label);
      if(limit) input.maxLength=limit;
      if(value!==undefined) input.value=value;
      return input;
    }
    const title=field("标题","input",n?.title||"",100);
    title.required=true;
    const project=field("所属项目","select");
    const id=n?.project??projects.value;
    for(const p of [...data.projects,{id:"",name:"未分类"}]) {
      const option=add("option",project,p.name);
      option.value=p.id;
      option.selected=p.id===id || (!p.id && !data.projects.some(x=>x.id===id));
    }
    const tags=field("标签","input",n?.tags||"",180);
    tags.placeholder="空格或逗号分隔";
    const text=field("正文 · Markdown / 公式","textarea",n?.body||"",48000);
    text.placeholder="记录思路，使用 $…$ 插入公式";
    const preview=add("div",form);
    preview.className="lh-note-preview";
    preview.hidden=true;
    const actions=add("footer",form);
    const toggle=add("button",actions,"预览");
    toggle.type="button";
    toggle.onclick=()=>{
      reader.abort();
      reader=new AbortController();
      preview.replaceChildren();
      text.hidden=!text.hidden;
      preview.hidden=!text.hidden;
      toggle.textContent=text.hidden?"继续编辑":"预览";
      if(text.hidden) markdown(text.value||"暂无正文",preview);
      else text.focus();
    };
    const cancel=add("button",actions,"取消");
    cancel.type="button";
    cancel.onclick=()=>{lock(false);shown=null;display(data);status.textContent="已取消编辑";};
    add("button",actions,"保存").className="primary";
    form.onsubmit=e=>{
      e.preventDefault();
      if(!title.value.trim()){title.focus();return;}
      void save(n,{title:title.value,project:project.value,tags:tags.value,body:text.value,
        favorite:!!n?.favorite,trash:false});
    };
    (n?text:title).focus();
  }
  create.onclick=()=>edit(null);
  async function render() {
    const seq=++searchTicket;
    const query=search.value.trim();
    const removed=filter.value==="trash";
    let hits;
    if(query) {
      try {
        const rows=await session.call({op:"searchNotes",query,trash:removed});
        if(!session || editing || seq!==searchTicket)return;
        hits=new Map(rows.map(r=>[r.uid,r]));
      } catch {
        if(session && seq===searchTicket)status.textContent="本机搜索失败，请重试";
        return;
      }
    }
    const names=new Map(data.projects.map(p=>[p.id,p.name]));
    const folder=n=>names.has(n.project)?n.project:"";
    const name=n=>names.get(n.project)||"未分类";
    const rows=(removed?data.trash||[]:data.notes).filter(n=>
      (filter.value!=="favorite" || n.favorite) &&
      (projects.value==="*" || projects.value===folder(n)) &&
      (!hits || hits.has(n.uid)));
    const current=rows.find(n=>n.uid===selected)||rows[0];
    selected=current?.uid;
    list.replaceChildren();
    for(const n of rows) {
      const button=add("button",list);
      button.setAttribute("aria-pressed",String(n===current));
      add("b",button,(n.favorite?"★  ":"")+label(n.title));
      add("small",button,name(n)+" · "+n.count+" 笔"+(n.dirty?" · 待同步":""));
      if(n.tags) add("small",button,"#"+n.tags.replaceAll(" ","  #"));
      const match=hits?.get(n.uid);
      if(match)add("small",button,match.field+" · "+match.excerpt);
      button.onclick=()=>{selected=n.uid;render();};
    }
    if(current && current.version===shown) return;
    shown=current?.version;
    const check=++ticket;
    reader?.abort();
    reader=new AbortController();
    page.replaceChildren();
    if(!current) {
      add("p",page,removed?"回收站里没有匹配的笔记":data.notes.length?"当前筛选下没有笔记":"点「＋ 新建笔记」，或在平板把题目存为笔记。");
      return;
    }
    const title=add("h2",page,label(current.title));
    add("small",page,name(current)+"  /  "+new Date(current.modified).toLocaleString()+(current.dirty?"  /  待同步":""));
    session.call({op:"note",uid:current.uid}).then(n=>{
      if(ticket!==check) return;
      if(!!n.trash!==removed || n.version!==shown) {shown=null;return;}
      const actions=add("footer",page);
      if(!removed) {
        const editButton=add("button",actions,"编辑");
        editButton.className="primary";
        editButton.onclick=()=>edit(n);
        add("button",actions,n.favorite?"取消收藏":"收藏").onclick=()=>save(n,{...editable(n),favorite:!n.favorite});
      }
      add("button",actions,removed?"恢复":"移入回收站").onclick=()=>save(n,{...editable(n),trash:!removed});
      if(n.body) { add("h3",page,"笔记正文");markdown(n.body); }
      if(n.prompt) { add("h3",page,"题干");markdown(n.prompt); }
      if(n.png) {
        const zoom=add("button",page,"放大笔迹");
        const viewport=add("section",page);
        const img=add("img",viewport);
        img.alt="笔迹与题图";
        img.src="data:image/png;base64,"+n.png;
        zoom.onclick=img.onclick=()=>{
          const large=img.classList.toggle("large");
          zoom.textContent=large?"适应宽度":"放大笔迹";
        };
      } else add("p",page,"暂无笔迹");
      if(n.feedback) { add("h3",page,"AI 反馈");markdown(n.feedback); }
    }).catch(()=>{if(ticket===check){shown=null;title.textContent="读取失败，请重新打开笔记";}});
  }
  function display(next) {
    const changed=!data || JSON.stringify(data.notes)!==JSON.stringify(next.notes) || JSON.stringify(data.trash)!==JSON.stringify(next.trash) ||
      JSON.stringify(data.projects)!==JSON.stringify(next.projects);
    data=next;
    if(editing || (!changed && shown)) return;
    const prev=projects.value;
    projects.replaceChildren();
    for(const p of [{id:"*",name:"全部项目"},...data.projects,{id:"",name:"未分类"}])
      add("option",projects,p.name).value=p.id;
    const kept=projects.dataset.ready && [...projects.options].find(o=>o.value===prev);
    (kept||projects.options[0]).selected=true;
    projects.dataset.ready="1";
    render();
  }
  filter.onchange=projects.onchange=()=>{if(data && !editing)void render();};
  search.oninput=()=>{
    searchTicket++;
    clearTimeout(typing);
    typing=setTimeout(()=>{if(session && data && !editing)void render();},90);
  };
  async function sync(active) {
    if(session!==active) return;
    const poll=active.poll=(active.poll||0)+1;
    let delay=1600;
    try {
      if(editing || saving) return;
      const next=await active.call({op:"notes",owner:active.owner,usb:active.usb,launch:active.launch});
      if(session!==active || poll!==active.poll || saving) return;
      active.resume=!!next.resume;
      if(data && next.notes.some(n=>n.title.startsWith("冲突副本 · ") &&
          !data.notes.some(old=>old.uid===n.uid))) conflictUntil=Date.now()+15000;
      display(next);
      if(editing) return;
      status.textContent=next.pending ? "同步中 · 剩余 "+next.pending+" 份" :
        conflictUntil>Date.now() ? "两端修改有冲突，已保留两版 · 可搜索「冲突副本」" :
        "已同步 · "+next.notes.length+" 份";
      status.textContent+=" · "+connectionLabel(next);
      if(next.pending) delay=70;
    } catch(e) {
      if(session===active && poll===active.poll && !editing && !saving)
        status.textContent=e.message?.includes("仅做题") ? "本机副本 · "+e.message : "电脑本地 · "+e.message+" · 自动重试";
    } finally {
      active.launch=false;
      if(session===active && poll===active.poll) timer=setTimeout(()=>sync(active),delay);
    }
  }
  function start(active) {
    session=active;
    status.textContent="正在同步…";
    mode.hidden=!active.paired;
    mode.textContent=active.usb?"切换到无线":"切换到 USB";
    void sync(active);
  }
  open.onclick=async()=>{
    if(session) return;
    dialog.showModal();
    const active=session=begin();
    status.textContent="读取本机笔记…";
    try {
      const cached=await active.call({op:"library"});
      if(session===active) display(cached);
    } catch(e) { status.textContent=e.message; }
    if(session===active) start(active);
  };
  mode.onclick=()=>{
    clearTimeout(timer);
    start({...session,usb:!session.usb,launch:true,resume:false});
  };
  close.onclick=()=>dialog.close();
  dialog.oncancel=e=>{if(editing || saving) e.preventDefault();};
  const dispose=()=>{
    clearTimeout(timer);
    clearTimeout(typing);
    searchTicket++;
    reader?.abort();
    page.replaceChildren();
    ticket++;
    lock(false);
    shown=null;
    const old=session;
    session=null;
    old?.finish(old.usb,old.resume);
  };
  dialog.onclose=dispose;
  return dispose;
}

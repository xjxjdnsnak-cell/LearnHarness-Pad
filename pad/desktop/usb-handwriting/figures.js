import { embedLearnerImage } from "../../../src/core/learner-image-svg.ts";

const raster = /^data:image\/(?:png|jpeg|webp|gif);base64,[a-z0-9+/]+=*$/i;
const snapshotId = /^[a-f0-9]{64}$/;

// Only references to this session's snapshots or embedded image data resolve automatically.
// External links are never fetched by the plugin or handed to the tablet.
export function extractFigures(text, session, sources=[]) {
  const prefix="/api/chats/"+encodeURIComponent(session)+"/images/";
  const prompt=text.replace(/!\[([^\]\n]*)\]\(\s*<?([^\s)>]+)>?(?:\s+["'][^"\n']*["'])?\s*\)/g,
    (_,alt,url)=>{
      const id=url.startsWith(prefix) ? url.slice(prefix.length) : "";
      const label=alt ? " · "+alt : "";
      if (raster.test(url)) sources.push({src:url});
      else if (snapshotId.test(id)) sources.push({id});
      else return "〔外部题图"+label+"，请在电脑选图〕";
      return "〔图 "+sources.length+label+"〕";
    });
  return {prompt,sources};
}

export function sessionFigures(view) {
  const items=[];
  for (const message of view.transcript || []) for (const p of message.parts) {
    const figure=p.type==="data-subagent-artifact" && p.data?.kind==="visual" ? p.data.result :
      p.type==="tool-visual" ? p.output : null;
    const image=p.type==="tool-show_image" ? p.output : null;
    if (figure?.svg) items.push({svg:figure.svg,id:figure.image?.snapshotId});
    else if (snapshotId.test(image?.snapshotId)) items.push({id:image.snapshotId});
  }
  for (const m of view.messages || []) {
    if (m.role!=="user" || !Array.isArray(m.content)) continue;
    for (const c of m.content) if (c.type==="image" && /^image\/(png|jpeg|webp|gif)$/.test(c.mimeType))
      items.push({src:"data:"+c.mimeType+";base64,"+c.data});
  }
  return items.reverse().slice(0,16);
}

async function resolveSource(item,session) {
  if (item.file) return item.file;
  if (raster.test(item.src)) return item.src;
  let image;
  if (item.id && snapshotId.test(item.id)) {
    const response=await fetch("/api/chats/"+encodeURIComponent(session)+"/images/"+item.id,
      {redirect:"error",cache:"no-store"});
    if (response.ok) image=await response.json();
    if (!image || !/^image\/(png|jpeg)$/.test(image.mimeType)) throw new Error("题图快照不可用");
  }
  if (item.svg) {
    const svg=image ? embedLearnerImage(item.svg,image) : item.svg;
    return new Blob([svg],{type:"image/svg+xml"});
  }
  if (image) return "data:"+image.mimeType+";base64,"+image.data;
  throw new Error("无法读取题图");
}

async function decode(source) {
  const url=typeof source==="string" ? source : URL.createObjectURL(source);
  try {
    const img=new Image();
    img.src=url;
    await img.decode();
    if (!img.naturalWidth || !img.naturalHeight || img.naturalWidth*img.naturalHeight>40000000)
      throw new Error("图片尺寸过大，请先裁剪");
    return img;
  } finally { if (typeof source!=="string") URL.revokeObjectURL(url); }
}

// Normalize before crossing the plugin boundary. Only pixels, never SVG markup or EXIF.
export async function composeFigures(items, session) {
  if (!items.length || items.length>4) throw new Error("每题一次可排入 1～4 张图");
  const canvas=document.createElement("canvas");
  canvas.width=1600;
  canvas.height=1600;
  const ctx=canvas.getContext("2d");
  ctx.fillStyle="#fff";
  ctx.fillRect(0,0,1600,1600);
  const columns=items.length===1 ? 1 : 2;
  const cell=columns===1 ? 1600 : 790;
  const height=items.length<=2 ? 1600 : 790;
  let w=0,h=0;
  for(let i=0;i<items.length;i++) {
    const img=await decode(await resolveSource(items[i],session));
    const scale=Math.min(cell/img.naturalWidth,height/img.naturalHeight);
    const x=(i%columns)*(cell+20),y=Math.floor(i/columns)*(height+20);
    const width=Math.max(1,Math.round(img.naturalWidth*scale)), high=Math.max(1,Math.round(img.naturalHeight*scale));
    ctx.drawImage(img,x,y,width,high);
    w=Math.max(w,x+width);h=Math.max(h,y+high);
  }
  const out=document.createElement("canvas");
  out.width=w;out.height=h;
  out.getContext("2d").drawImage(canvas,0,0);
  for (const q of [0,.9,.75,.55]) {
    const src=q ? out.toDataURL("image/jpeg",q) : out.toDataURL();
    if (src.length<1000000) return src;
  }
  throw new Error("题图过大，请先裁剪");
}

export async function prepareFigure(image) {
  if (!image) return null;
  const img=await decode(image.src);
  const scale=Math.min(480/img.naturalWidth,360/img.naturalHeight);
  return {...image,box:[24,24,img.naturalWidth*scale,img.naturalHeight*scale]};
}

export function picker(add,panel,getContext,choose,tools=panel) {
  const open=add("button",tools,"添加题图");
  open.type="button";
  const dialog=add("dialog",panel);
  dialog.className="lh-picture-picker";
  dialog.setAttribute("aria-label","选择题图");
  const bar=add("header",dialog);
  add("strong",bar,"选择本题底图");
  const close=add("button",bar,"取消");
  close.onclick=()=>dialog.close();
  add("p",dialog,"选中的图会固定在纸面，缩放时与笔迹一起移动。更换或移除底图会保留原有笔迹。");
  const input=add("input",dialog);
  input.type="file";
  input.accept="image/png,image/jpeg,image/webp,image/gif";
  input.multiple=true;
  const status=add("p",dialog);
  status.setAttribute("role","status");
  const gallery=add("section",dialog);
  const remove=add("button",dialog,"移除题图");
  let generation=0, busy=false;
  function reset() {
    generation++;
    if (dialog.open) dialog.close();
    gallery.replaceChildren();
    input.value="";
  }
  async function select(items) {
    if (busy) return;
    busy=true;
    const token=generation;
    status.textContent="正在准备题图…";
    try {
      await choose(items,()=>generation===token && dialog.open);
      if (token===generation) reset();
    } catch(e) { if (token===generation) status.textContent=e.message || "图片无法读取，请换一张"; }
    finally { busy=false; }
  }
  remove.onclick=()=>select([]);
  function files(list) {
    const items=Array.from(list).filter(f=>/^image\/(png|jpeg|webp|gif)$/.test(f.type)).map(file=>({file}));
    if(items.length) void select(items);
  }
  input.onchange=()=>files(input.files);
  dialog.onpaste=e=>{
    if(e.clipboardData?.files.length) { e.preventDefault();e.stopPropagation();files(e.clipboardData.files); }
  };
  open.onclick=async ()=>{
    reset();
    const token=generation;
    const context=getContext();
    if(!context) return;
    remove.hidden=!context.present;
    dialog.showModal();
    const list=sessionFigures(context.view);
    status.textContent="可直接粘贴截图（Ctrl+V），或选择 1～4 张本地图片。";
    if(context.inline.length) {
      const restore=add("button",gallery,"使用题干内嵌图");
      restore.onclick=()=>select(context.inline);
    }
    for (const item of list) {
      try {
        const src=await composeFigures([item],context.session);
        if (generation!==token || !dialog.open) break;
        const b=add("button",gallery);
        const img=add("img",b);
        img.alt="使用会话中的这张图";
        img.src=src;
        b.onclick=()=>select([item]);
      } catch { /* Unavailable snapshots are not selectable. */ }
    }
  };
  return {reset, update(enabled,present) {
    open.disabled=!enabled;
    open.textContent=present?"更换题图":"添加题图";
  }};
}

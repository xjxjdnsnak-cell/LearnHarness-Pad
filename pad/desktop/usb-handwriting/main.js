import { extractFigures, composeFigures, prepareFigure, picker } from "./figures.js";
import { choiceLayout, ChoiceBridge } from "./choices.js";
import { startReview, updateReview, feedbackPacket } from "./feedback.js";
import { WritingBridge } from "./writing.js";
import { notebook } from "./notebook.js";
import { pairing, connectionLabel } from "./pairing.js";
import { PanelSession } from "./session.js";
import { DemoShelf } from "./demos.js";
import { studyWindow } from "./study-window.js";

// Only the learner-facing projection is sent. Never pass the transcript or a tool payload.
export function identity(target) {
  const question = target.type === "answer" || target.type === "plugin-question-answer";
  if (!question && target.type !== "thinking" && target.type !== "plugin-problem-submission") return;
  if (target.type !== "thinking" && !target.channels.includes("thinking")) return;
  const part = question ? target.question : target.problem;
  const o = part.occurrence;
  if (!target.sessionId || !o?.messageId || !Number.isInteger(o.contentIndex) || !o.toolCallId || !o.toolName) return;
  return JSON.stringify([target.sessionId,target.type,o.messageId,o.contentIndex,o.toolCallId,o.toolName]);
}

export function project(input) {
  const id = identity(input);
  if (!id || input.available === false || input.revealed === false) return;
  const layout=choiceLayout(input);
  const sources=[];
  const clean=text=>extractFigures(text,input.sessionId,sources).prompt;
  let prompt;
  const rows=[];
  if (input.type === "answer") {
    const q = input.question;
    prompt=clean([q.question,q.context].filter(Boolean).join("\n"));
    if (q.mode!=="text") q.options.forEach((opt,i)=>{
      const line=(layout ? String.fromCharCode(65+i) : i+1)+". "+opt.label+
        (opt.description ? "  "+opt.description : "");
      if (prompt) prompt+="\n";
      if (layout) rows.push(prompt.length);
      prompt+=clean(line);
    });
  } else {
    const text=input.type==="plugin-question-answer" ? input.input.question : input.problem.statement;
    if (typeof text!=="string") return;
    prompt=clean(text);
  }
  // UTF-16 offsets into the learner-facing text, after image substitution. No
  // extra copies of answers, private values or inference from A./B. in prose.
  if (prompt.trim()) return {identity:id,prompt,layout,...(rows.length ? {rows} : {}),
    ...(sources.length ? {sources} : {})};
}

export function roleSummary(roles) {
  if (!roles) return "";
  const parts=[];
  if (roles.final) parts.push("最终解法 "+roles.final+" 笔（采用）");
  if (roles.draft) parts.push("草稿 "+roles.draft+" 笔"+(roles.final ? "（探索过程）" : ""));
  if (roles.discarded) parts.push("作废 "+roles.discarded+" 笔（已放弃，不属于最终答案）");
  return parts.join("，");
}

function interpretation(roles) {
  if (!roles.final && !roles.draft) return "手写内容已全部作废，不能据此判断所用方法。";
  const method=roles.final
    ? "以标记的最终解法为准。若与提交答案矛盾，指出差异。"
    : "未标记最终解法。请结合实际提交的选项或答案与草稿，依据能对应结果的具体步骤判断所用方法。";
  return method+"作废步骤只供了解尝试。多种解法都说得通、笔迹不清或证据不足时，说明无法确定，勿把试错归为最终解法的错误。";
}

export function attach(input, png, roles) {
  const channel = input.type === "thinking" ? "content" : "thinking";
  const content = input[channel];
  const image = { type:"image", mimeType:"image/png", data:png };
  const summary=roleSummary(roles);
  const note=summary && "【平板自动说明 · 思考附图 "+(content.images.length+1)+"】"+summary+"。"+interpretation(roles);
  const text=summary ? (content.text ? content.text+"\n\n" : "")+note : content.text;
  return { ...input, [channel]:{ ...content, text, images:[...content.images,image] } };
}

// Keep the confirmed page as one image. Only append the incoming tip coordinates
// to the overlay while the pen moves. No image decoding per pointer sample.
function liveOverlay(doc,paper) {
  const make=tag=>doc.createElementNS("http://www.w3.org/2000/svg",tag);
  const layer=make("svg"), base=make("image"), backdrop=make("image");
  layer.classList.add("lh-ink-live");
  layer.style.display="none";
  layer.append(backdrop,base);
  paper.append(layer);
  const strokes=new Map();
  let bounds, figure;
  function background(next) {
    if (next?.id===figure?.id) return;
    figure=next;
    bounds=null;
    if (!next) { backdrop.removeAttribute("href");return; }
    backdrop.setAttribute("href",next.src);
    ["x","y","width","height"].forEach((attr,i)=>backdrop.setAttribute(attr,String(next.box[i])));
  }
  function reset(){
    background(null);
    for(const line of strokes.values()) line.node.remove();
    strokes.clear();
    bounds=null;
    layer.style.display="none";
    base.removeAttribute("href");
    delete base.dataset.version;
  }
  function draw(event,preview) {
    if(event.clear) {
      strokes.get(event.clear)?.node.remove();
      strokes.delete(event.clear);
    }
    if(event.points?.length) {
      let line=strokes.get(event.stroke);
      if(!line) {
        const node=make("polyline");
        node.setAttribute("stroke","#"+(event.color & 0xffffff).toString(16).padStart(6,"0"));
        node.setAttribute("stroke-opacity",String((event.color>>>24)/255));
        node.setAttribute("stroke-width",String(event.width));
        layer.append(node);
        line={node,points:event.points.slice(0,2).join(" ")};
        strokes.set(event.stroke,line);
      }
      line.points+=" "+event.points.join(" ");
      line.node.setAttribute("points",line.points);
    }
    if(!strokes.size) {
      if (!figure || preview?.data) {reset();return false;}
      bounds=null;
    }
    if(figure && !bounds) {
      const [x,y,w,h]=figure.box;
      bounds=[x-16,y-16,x+w+16,y+h+16];
    }
    if(preview?.box) {
      const [x,y,w,h]=preview.box;
      if(base.dataset.version!==preview.version) {
        base.dataset.version=preview.version;
        base.setAttribute("href","data:image/svg+xml;base64,"+preview.svg);
        for(const [k,v] of Object.entries({x,y,width:w,height:h})) base.setAttribute(k,String(v));
      }
      if(!bounds) bounds=[x,y,x+w,y+h];
      else bounds=[Math.min(x,bounds[0]),Math.min(y,bounds[1]),Math.max(x+w,bounds[2]),Math.max(y+h,bounds[3])];
    } else base.removeAttribute("href");
    const pts=event.points||[];
    for(let i=0;i<pts.length;i+=2){
      const x=pts[i],y=pts[i+1];
      if(!bounds) bounds=[x-120,y-80,x+120,y+80];
      if(x<bounds[0]+5) bounds[0]=x-40;
      if(y<bounds[1]+5) bounds[1]=y-40;
      if(x>bounds[2]-5) bounds[2]=x+40;
      if(y>bounds[3]-5) bounds[3]=y+40;
    }
    if(!bounds) return false;
    const [l,t,r,b]=bounds;
    layer.setAttribute("viewBox",[l,t,r-l,b-t].join(" "));
    layer.style.display="block";
    return true;
  }
  layer.onclick=()=>paper.classList.toggle("zoom");
  return {draw,reset,background,active:()=>layer.style.display==="block"};
}

// Keep the sidebar on the host's own Markdown/KaTeX renderer. The source
// remains unmodified in the protocol, notebook and hand-in.
export function printedStem(page) {
  const raw=page?.prompt || "";
  const stem=page?.rows?.length ? raw.slice(0,page.rows[0]).trimEnd() : raw;
  const [first,...rest]=stem.split("\n");
  const heading=first.replace(/^#+\s*/,"").replace(/\*\*|\$/g,"").trim();
  const match=/^第\s*([0-9零〇一二三四五六七八九十百]+)\s*题(?:\s*[（(]\s*共\s*\d+\s*题\s*[）)])?[.。:：]?$/.exec(heading);
  const body=rest.join("\n").trimStart();
  return match && body ? {title:"第 "+match[1]+" 题",body} : {title:"本题",body:stem || raw};
}

function questionReader(add,panel,mount) {
  const section=add("section",panel);
  section.className="lh-paper-question";
  section.hidden=true;
  const label=add("div",section);
  const name=add("strong",label);
  const receipt=add("span",label);
  const slot=add("article",section);
  let widget,previous;
  function reset() {
    widget?.dispose();
    widget=previous=undefined;
    slot.replaceChildren();
    section.hidden=true;
  }
  return {reset,show(page,status) {
    if(!page) { if(previous) reset(); return; }
    receipt.textContent=status;
    if(previous?.identity===page.identity && previous.prompt===page.prompt) return;
    reset();
    previous=page;
    const {title,body}=printedStem(page);
    name.textContent=title;
    section.hidden=false;
    // Inline images have already become local figure labels. Do not let
    // reference-syntax images or embedded HTML issue extra network requests.
    const text=body.replace(/!\[/g,"&#33;[").replace(/<(img|image|source|video|audio|iframe|embed|object|svg|link|style|script)\b/gi,"&lt;$1");
    try { widget=mount(slot,text); }
    catch { slot.textContent=body; }
    slot.scrollTop=slot.scrollLeft=0;
  }};
}

function createPreview(root, stop, changeTransport, read, getContext, choose, beginNotes, configure, markdown, course=false) {
  const doc = root.ownerDocument;
  const add = (tag, parent, text) => {
    const node = doc.createElement(tag);
    if (text) node.textContent = text;
    parent.append(node);
    return node;
  };
  const panel = add("section",root);
  panel.className = "lh-usb-panel";
  const header = add("header",panel);
  const connection=add("button",header);
  connection.type="button";
  connection.className="lh-paper-connection";
  const status=add("strong",connection,"正在连接平板…");
  const caret=add("span",connection,"⌄");
  caret.setAttribute("aria-hidden","true");
  const mode = add("button",panel,"切换到 USB");
  mode.type = "button";
  mode.hidden = true;
  mode.onclick = () => {
    mode.textContent = changeTransport() ? "切换到无线" : "切换到 USB";
    status.textContent = "正在切换…";
  };
  const setup=pairing(add,panel,configure);
  const row=panel.querySelector(".lh-local-row");
  row.append(mode);
  const route=add("span",row);
  route.className="lh-paper-route";
  let connectedBefore=false;
  function expand(open) {
    connection.setAttribute("aria-expanded",String(open));
    row.hidden=!open;
  }
  expand(true);
  connection.onclick=()=>expand(row.hidden);
  const reader=questionReader(add,panel,markdown);
  const paperBar=add("section",panel);
  paperBar.className="lh-paper-bar";
  const paperLabel=add("strong",paperBar,"手写原稿");
  const pictures=picker(add,panel,getContext,choose,paperBar);
  pictures.update(false,false);
  const paper = add("div",panel);
  const hint = add("span",paper,"请在平板打开 Learn Harness Pad");
  const image = add("img",paper);
  image.alt = "本题手写思考";
  image.hidden = true;
  image.onclick = () => paper.classList.toggle("zoom");
  const live=liveOverlay(doc,paper);
  const inspect = add("button",panel,"查看提交原图");
  const breakdown = add("small",panel);
  breakdown.className="lh-ink-roles";
  panel.insertBefore(breakdown,inspect);
  inspect.type = "button";
  inspect.disabled = true;
  const dialog = add("dialog",panel);
  dialog.className = "lh-ink-original";
  dialog.setAttribute("aria-label","提交原图");
  const bar = add("header",dialog);
  const caption = add("strong",bar);
  const close = add("button",bar,"关闭");
  close.type = "button";
  close.onclick = () => dialog.close();
  const viewport = add("div",dialog);
  const original = add("img",viewport);
  original.alt = "平板导出的手写原图";
  const tools = add("nav",dialog);
  const message = add("span",tools);
  message.setAttribute("role","status");
  let request = 0, version, ready = false, loading = false;
  function zoom(scale) {
    original.style.width = scale ? original.naturalWidth * scale + "px" : "";
    original.classList.toggle("actual",!!scale);
    viewport.scrollTop = viewport.scrollLeft = 0;
    for (const b of tools.querySelectorAll("button"))
      b.setAttribute("aria-pressed",String(Number(b.value) === scale));
  }
  for (const [label,scale] of [["适应窗口",0],["100%",1],["200%",2]]) {
    const b = add("button",tools,label);
    b.type = "button";
    b.value = String(scale);
    b.onclick = () => zoom(scale);
  }
  original.onclick = () => zoom(original.style.width ? 0 : 1);
  const refresh = add("button",bar,"刷新原图");
  refresh.type = "button";
  bar.insertBefore(refresh,close);
  const warning = add("small",panel);
  warning.setAttribute("role","status");
  function enabled() {
    inspect.disabled = !ready || loading;
    refresh.disabled = inspect.disabled;
    inspect.textContent = loading ? "正在读取原图…" : "查看提交原图";
  }
  function cancelRead() {
    request++;
    loading = false;
    enabled();
  }
  function clear() {
    cancelRead();
    version = undefined;
    original.removeAttribute("src");
    warning.textContent = "";
  }
  dialog.onclose = clear;
  function invalidate() {
    if (!loading && !version) return;
    if (loading) cancelRead();
    if (dialog.open) {
      version = undefined;
      message.textContent = "笔迹已更新，原图已过期，请刷新";
      dialog.classList.add("stale");
    } else {
      warning.textContent = "笔迹已更新，请抬笔后再查看";
    }
  }
  inspect.onclick = refresh.onclick = async () => {
    const ticket = ++request;
    loading = true;
    warning.textContent = "";
    enabled();
    try {
      const frame = await read();
      if (ticket !== request) return;
      if (!frame.count) throw new Error("当前题目没有笔迹");
      version = frame.version;
      original.src = "data:image/png;base64," + frame.png;
      caption.textContent = "提交原图 · " + frame.count + " 笔";
      message.textContent = roleSummary(frame.roles) || "提交时自动读取最新稿";
      dialog.classList.remove("stale");
      zoom(0);
      if (!dialog.open) dialog.showModal();
    } catch (error) {
      if (ticket === request) (dialog.open ? message : warning).textContent = String(error.message || error);
    } finally {
      if (ticket === request) { loading = false; enabled(); }
    }
  };
  const note=add("small",panel);
  note.className="lh-paper-notice";
  note.setAttribute("role","status");
  const footer=add("footer",panel);
  const scope=add("button",footer,"连接详情");
  scope.type="button";
  scope.onclick=()=>{ expand(true); connection.focus(); };
  const exit=add("button",footer,"退出联动");
  exit.type="button";
  exit.title="停止同步，之后只提交电脑上的内容";
  exit.onclick=stop;
  const disposeNotes=notebook(add,panel,header,()=>beginNotes(!mode.hidden,usb=>{
    mode.textContent=usb?"切换到无线":"切换到 USB";
  }));
  const more=add("button",header,"•••");
  more.type="button";
  more.setAttribute("aria-label","连接与配对");
  more.onclick=()=>expand(row.hidden);
  return {
    paired() { mode.hidden = false; },
    connection(info) {
      setup.show(info);
      mode.hidden=course || !info.paired;
      mode.textContent="切换到 USB";
    },
    picture(enabled,figure) {
      pictures.update(enabled,!!figure);
      live.background(figure);
    },
    ink(event,preview) {
      if (event.points?.length) invalidate();
      const active=live.draw(event,preview);
      image.hidden=active || !preview;
      hint.hidden=active || !!preview;
    },
    reset() {
      pictures.reset();
      reader.reset();
      breakdown.textContent="";
      pictures.update(false,false);
      live.reset();
      paper.classList.remove("zoom");
      image.hidden = true;
      image.removeAttribute("src");
      delete image.dataset.version;
      ready = false;
      if (dialog.open) dialog.close();
      clear();
    },
    show(text, page, png, message, connected, detail = "", receipt="") {
      // A short in-progress poll must not reopen the pairing controls.
      if(connected!==undefined && connected!==connectedBefore) {
        if(panel.querySelector(".lh-local-pair").hidden) expand(!connected);
        connectedBefore=connected;
      }
      if(route.textContent!==detail)route.textContent=detail;
      const scopeLabel=course ? (detail.includes("含项目笔记")?"本课与笔记":"独立学习") :
        detail.includes("仅做题")?"仅做题":detail.includes("含项目笔记")?"含项目笔记":"连接详情";
      if(scope.textContent!==scopeLabel)scope.textContent=scopeLabel;
      connection.title=detail || "连接与配对";
      status.classList.toggle("connected",!!connected);
      ready = connected && !!png;
      if (!connected) {
        if (dialog.open) dialog.close();
        clear();
      } else if (version && version !== png?.version) invalidate();
      enabled();
      // USB already returns a flattened PNG. Never cover it with the empty background.
      live.draw({},png);
      status.textContent=text;
      const summary=roleSummary(png?.roles);
      const count=png?.count;
      paperLabel.textContent="手写原稿"+(count ? " · "+count+" 笔" : "");
      breakdown.textContent=png?.roles?.final || png?.roles?.discarded ? summary : "";
      reader.show(page,receipt);
      image.hidden = live.active() || !png;
      hint.hidden = live.active() || !!png;
      hint.textContent = message || "在平板上写下你的思路";
      if (!png) warning.textContent = "";
      if (png && image.dataset.version !== png.version) {
        image.src = png.svg ? "data:image/svg+xml;base64,"+png.svg : "data:image/png;base64,"+png.data;
        image.dataset.version = png.version;
      }
      if (!png) { image.removeAttribute("src"); delete image.dataset.version; }
      const notice=(png || live.active()) && message || "";
      if(note.textContent!==notice) note.textContent=notice;
    },
    dispose() { setup.dispose();disposeNotes(); this.reset(); panel.remove(); }
  };
}

// A hidden teaching check is already a question. A practice pause only has
// a Next button. Neither allows sending the composer or reading a hidden prompt.
export function nextControl(doc,view,review) {
  if(!doc || !view.input || view.busy || view.compacting || view.status==="error" ||
      (view.reconciliation && view.reconciliation!=="ready") ||
      doc.querySelector("dialog[open],[aria-modal=true]")) return;
  const input=view.input;
  const practice=(view.kind==="practice" || review.practice) && input.type==="text" && !view.composer?.text?.trim();
  const key=practice ? "practice:"+review.id :
    input.revealed===false && input.available!==false && identity(input);
  if(!key || key===review.page.identity) return;
  const selector=practice ? 'form[data-testid="composer"] button[data-testid="next-problem-button"]' :
    'button[data-testid="teach-check-reveal"]';
  const buttons=[...doc.querySelectorAll(selector)].filter(el=>!el.disabled &&
    !el.closest('[inert],[hidden],[aria-hidden="true"],[aria-disabled="true"],[aria-busy="true"]') &&
    el.getClientRects().length);
  if(buttons.length!==1) return;
  const button=buttons[0];
  if(practice) {
    const form=button.closest("form");
    const editor=form.querySelector('[contenteditable="true"]');
    if(!editor || editor.textContent.trim() || editor.querySelector('[contenteditable=false]') ||
        form.querySelector('[data-testid="pending-images"]')) return;
  }
  return {button,identity:key,practice};
}

// Snapshot only the intended answer for the lifetime of the native click.
// The durable receipt contains neither the answer nor the image.
export function matchesIntent(attempt,input) {
  const answer=input.type==="answer" ? input.answer : null;
  if(attempt.confidence!==undefined && answer?.confidence!==attempt.confidence)return false;
  if(attempt.values) {
    return !answer?.dontKnow && !answer?.other && answer?.values?.length===attempt.values.length &&
      attempt.values.every(value=>answer.values.includes(value));
  }
  if(attempt.text===undefined)return false;
  if(attempt.kind==="thinking")return input.type==="thinking" && (input.content.text||"").trim()===attempt.text.trim();
  return !!answer && !answer.dontKnow && (answer.text||"").trim()===attempt.text.trim();
}

export function activate(ctx) {
  let current;
  function record(state,attempt,status) {
    const {id,version,count,identity,owner,usb}=attempt;
    const result={id,version,count,state:status};
    const offline=current!==state || state.owner!==owner || state.page?.identity!==identity;
    void ctx.call("exchange",{op:"receipt",owner,identity,usb,result,offline}).catch(()=>{
      if(!offline && current===state && state.owner===owner && state.page?.identity===identity)
        state.retryReceipt={identity,result};
    });
  }
  // Claim a tablet tap before clicking the native submit control, which may
  // synchronously start an interceptor. A rejected tap is safe to retry only
  // if we know no host submission was initiated.
  function submitIntent(state,page,offer,command,apply) {
    if(!command?.attempt) return apply();
    if(state.attempts.has(command.attempt))return;
    state.attempts.add(command.attempt);
    if(state.attempts.size>128)state.attempts.delete(state.attempts.values().next().value);
    const attempt={id:command.attempt,version:command.version,count:command.count,
      identity:page.identity,owner:state.owner,usb:state.usb,confidence:offer?.confidence,
      values:offer?.selected?.map(i=>page.layout?.values[i]),text:offer?.text,kind:offer?.kind};
    if(!offer || state.intent || state.review || state.submitting || state.version!==attempt.version ||
       !(command.submit===true && offer.kind || command.index===-1 && attempt.values?.length)) {
      record(state,attempt,"unsent");
      return;
    }
    state.intent=attempt;
    if(apply()!=="submit" && state.intent===attempt) {
      state.intent=undefined;
      record(state,attempt,"unsent");
    }
  }
  const controls = new Map();
  const sessionView = state => current===state && state.session.read(controls.get(state.target));
  function close(state,manual=false) {
    if (current !== state) return;
    current = undefined;
    if(manual)state.release?.();
    clearTimeout(state.timer);
    state.controller.abort();
    state.panel?.dispose();
    controls.get(state.target)?.button.setAttribute("aria-pressed","false");
    ctx.refreshSubmissions();
    void ctx.call("exchange",{ op:"end", panelClosed:true,owner:state.owner, usb:state.usb }).catch(() => {});
  }

  function changeBinding(state) {
    state.binding++;
    state.check=undefined;
    state.choices.reset();
    state.writing.reset();
    state.watch=crypto.randomUUID();
  }

  function setPage(state, page) {
    if (page?.identity !== state.page?.identity) {
      state.intent=undefined;
      state.retryReceipt=undefined;
      changeBinding(state);
      state.ui?.reset();
      state.preview = undefined;
      state.version = "";
      state.sent = "";
      state.loaded = false;
      state.figure = null;
      state.figureError = "";
      state.page = page;
      state.ui?.show("正在切换题目…",page,undefined,"等待平板同步本题");
      ctx.refreshSubmissions();
    } else state.page = page;
  }

  function display(state,frame) {
    if(state.version!==frame.version) {
      state.preview=frame.count ? {count:frame.count,version:frame.version,data:frame.png,svg:frame.svg,box:frame.box,roles:frame.roles} : undefined;
      state.version=frame.version;
      ctx.refreshSubmissions();
    }
    const sent=state.sent===frame.version;
    state.ui?.picture(true,state.figure);
    const path=connectionLabel(frame)+(state.course?" · 独立学习":"")+
      (frame.shareNotes?" · 含项目笔记":state.course?" · 不同步笔记":frame.shareNotes===false?" · 仅做题":"");
    const receipt=sent ? "已随答案提交" : state.review ? (frame.count?"提交后有新笔迹":"已提交") :
      frame.count ? "电脑已收稿" : "";
    state.ui?.show("平板已连接",state.page,state.preview,
      state.review?.next ? "平板正在显示上题反馈，请在平板点「下一题」继续。" :
      state.figureError ||
        (state.figure && !frame.count ? "已同步题图，写下批注后会连同题图一起提交" : ""),true,path,receipt);
  }

  const unsubscribe=ctx.onNotification?.(({topic,data})=>{
    const state=current;
    if(topic!=="ink" || !state?.page || state.usb || data?.watch!==state.watch) return;
    if(data.reset) {
      changeBinding(state);
      state.ui?.reset();
      state.ui?.picture(false,state.figure);
      state.ui?.show("无线重连中",state.page,state.preview,"等待重新同步，暂时无法提交",false);
      return;
    }
    if(data.version) display(state,{...data,wireless:true});
    state.ui?.ink(data,state.preview);
  });
  const resync=ctx.onResync?.(()=>{
    // A desktop event-stream reopen can happen during the full PNG transfer.
    // Refresh the preview independently of the tablet/figure binding.
    if(current) current.refresh=true;
  });

  function pictureContext(state) {
    const view=sessionView(state);
    if (current!==state || !state.page || view?.surface!=="session" ||
        project(view.view.input)?.identity!==state.page.identity) return;
    return {session:view.sessionId,view:view.view,inline:state.page.sources||[],present:!!state.figure};
  }

  async function changePicture(state,items,valid) {
    const identity=state.page.identity;
    const src=items.length ? await composeFigures(items,state.sessionId) : null;
    if (!valid() || state.page?.identity!==identity || !pictureContext(state)) throw new Error("题目已切换");
    state.changing=true;
    try {
      await ctx.call("exchange",{op:"figure",identity,src});
      if (current!==state || state.page?.identity!==identity) return;
      changeBinding(state);
      state.version="";
      state.loaded=false;
      state.figure=null;
      state.figureError="";
      state.preview=undefined;
      state.ui?.reset();
      state.ui?.show("正在同步题图…",state.page,undefined,"正在等待平板确认底图");
    } finally { state.changing=false; }
  }

  async function loadPicture(state,page) {
    const identity=page.identity;
    let {image}=await ctx.call("exchange",{op:"figure",identity});
    if (image===undefined && page.sources?.length) {
      try {
        const src=await composeFigures(page.sources,state.sessionId);
        if (current!==state || state.page?.identity!==identity) return;
        image=(await ctx.call("exchange",{op:"figure",identity,src})).image;
      } catch { state.figureError="题图未加载，请点击「添加题图」选择截图"; }
    }
    const figure=await prepareFigure(image);
    if (current!==state || state.page?.identity!==identity) return;
    state.figure=figure;
    state.loaded=true;
    state.ui?.picture(true,figure);
  }

  async function update(state) {
    if (state !== current) return;
    if (state.browsing) return;
    const owner=state.owner;
    let wait = 360;
    const show = (title,message,connected) => state.ui?.show(title,state.page,state.preview,message,connected);
    try {
      const doc=state.session.doc;
      if (!doc) return;
      if(Date.now()>=(state.nextDemo || 0)) {
        state.demos.refresh();
        state.nextDemo=Date.now()+950;
      }
      // The host takes a full immutable session snapshot on read. Don't clone
      // long histories at the (faster) ink preview rate.
      const view = Date.now() >= state.nextView ? sessionView(state) : undefined;
      if (view?.surface === "session" && view.sessionId === state.sessionId) {
        const snapshot=view.view;
        if(state.course && !view.fromPanel) {
          const last=snapshot.transcript?.at(-1);
          const parts=last?.role==="assistant" ? last.parts : [];
          const start=parts.findLastIndex(p=>p.type==="step-start");
          const text=parts.slice(Math.max(0,start)).filter(p=>p.type==="text" && typeof p.text==="string")
            .map(p=>p.text).join("\n\n");
          state.courseLive={id:state.sessionId,turn:[last?.id,last?.role,snapshot.busy,snapshot.status,start].join("/"),
            text:text.slice(-24000)};
        }
        const candidate=project(snapshot.input);
        // The host may remove the native dock between delivering an answer
        // and its acceptance callback. Don't switch to standby in that gap.
        const awaiting=state.prepared;
        if(awaiting && (awaiting.signal.aborted || Date.now()>awaiting.until)) state.prepared=undefined;
        // Very old hosts without a transcript have no review protocol.
        if (state.review && snapshot.transcript) {
          const review=state.review;
          const action=!candidate && nextControl(doc,snapshot,review);
          if (view.fromPanel && Date.now()>=(review.nextRead || 0)) {
            review.nextRead=Date.now()+(review.text ? 1300 : 600);
            const result=await ctx.call("exchange",{op:"panelReview",identity:review.page.identity,
              before:review.before && [...review.before],problemId:review.problemId}).catch(()=>null);
            if (current!==state || owner!==state.owner || state.browsing || state.review!==review) return;
            if (result?.text) review.text=result.text;
          }
          if (view.fromPanel) snapshot.busy=!review.text && !action && !candidate;
          const pending=review.advancing;
          if(pending && candidate && candidate.identity!==review.page.identity &&
              (!pending.target || pending.target===candidate.identity)) {
            state.review=undefined;
            setPage(state,candidate);
          } else {
            if(pending && (snapshot.status==="error" || Date.now()>pending.deadline ||
                (candidate && candidate.identity!==review.page.identity))) review.advancing=undefined;
            if(review.advancing && !pending.target && action && !action.practice) {
              // Some practice sessions prepare a hidden teaching check after Next.
              pending.target=action.identity;
              action.button.click();
            }
            if(review.action?.button!==action?.button) review.ticket=review.next=undefined;
            review.action=action;
            updateReview(review,snapshot,review.advancing ? undefined : candidate || action);
            if(review.advancing) review.phase="advancing";
            setPage(state,review.page);
          }
        } else if(!state.submitting && (!state.prepared || state.review)) {
          if(state.review && candidate && candidate.identity!==state.page?.identity) {
            state.review=state.prepared=undefined;
          }
          setPage(state,candidate);
        }
        state.nextView = Date.now() + (state.review && (snapshot.busy || state.review.advancing) ? 300 : 900);
      }
      if (!state.page) {
        wait = 800;
        let ready;
        const pending=view || sessionView(state);
        const reveal=pending?.view.input?.revealed===false && nextControl(doc,pending.view,{page:{}});
        if (!reveal) state.check=undefined;
        else if (state.check?.identity!==reveal.identity || state.check.button!==reveal.button)
          state.check={...reveal,ticket:crypto.randomUUID()};
        const check=state.check;
        if(doc) {
          try { ready=await ctx.call("exchange",{op:"standby",owner,usb:state.usb,course:state.course,
            demo:state.demos.offer(),openCheck:check?.ticket}); } catch {}
          if(current!==state || owner!==state.owner || state.page || state.browsing)return;
          state.demos.receive(ready);
          if(check && state.check===check && (ready?.openCheck===check.ticket || state.course && ready?.ready && !check.practice)) {
            state.check=undefined;
            const live=sessionView(state)?.view;
            const fresh=live?.input?.revealed===false && nextControl(doc,live,{page:{}});
            if(fresh && fresh.button===check.button && fresh.identity===check.identity) {
              fresh.button.click();
              state.nextView=0;
              wait=80;
              return;
            }
          }
          wait=ready?.needDemo ? 40 : check ? 420 : 1500;
        }
        show(ready?.ready?"已连接 · 等待题目":"等待题目",
          ready?.demoV1 && check ? "平板可点「打开题目」开始本次检验" :
          state.demos.active && ready?.demoV1 ? "平板可打开互动演示" : "打开一道可作答的题目后会自动显示在平板上",!!ready?.ready);
        return;
      }
      const page = state.page;
      if (state.changing) return;
      if (!state.loaded) await loadPicture(state,page);
      if (current!==state || owner!==state.owner || state.browsing || !state.loaded || state.changing) return;
      const launch = state.launch;
      state.launch = false;
      const usb = state.usb;
      // Rotate only between polls. An in-flight response can carry a one-shot
      // tap, independent of the desktop preview event subscription.
      const refresh=state.refresh;
      if (refresh) {
        state.refresh=false;
        state.watch=crypto.randomUUID();
        state.ui?.reset();
      }
      const watch=state.watch,before=state.version;
      const known=refresh ? "" : before;
      const review=state.review;
      const feedback=feedbackPacket(review);
      const frozen=review || state.prepared;
      const choices=state.choices.offer(doc,frozen ? undefined : page);
      const liveInput=!frozen && !choices && sessionView(state);
      const editable=liveInput?.surface==="session" && liveInput.sessionId===state.sessionId && liveInput.view.input;
      const writing=state.writing.offer(doc,page,editable && project(editable)?.identity===page.identity ? editable : undefined);
      const retry=state.retryReceipt;
      if(retry?.identity===page.identity) {
        await ctx.call("exchange",{op:"receipt",owner:state.owner,identity:page.identity,usb,result:retry.result,offline:true});
        if(state.retryReceipt===retry)state.retryReceipt=undefined;
      }
      const frame = await ctx.call("exchange", {op:"sync", owner:state.owner, identity:page.identity,course:state.course,
        prompt:page.prompt,rows:page.rows,figureId:state.figure?.id,known,launch,usb,choices,feedback,writing,demo:state.demos.offer(),
        watch:ctx.onNotification && !usb ? watch : undefined});
      // The host rejects a submit on a scroll-collapsed form. Reopen that
      // form only on a matching tablet action, then recheck the whole offer.
      if (frame.tap && choices && state.choices.folded && frame.tap.token===choices.token && current===state &&
          !state.browsing && state.page===page && state.watch===watch && state.review===review &&
          (!frame.tap.version || frame.tap.version===frame.version)) {
        const active=sessionView(state);
        if(active && project(active.view.input)?.identity===page.identity &&
            state.choices.expandForTap(doc,page,frame.tap)) await new Promise(resolve=>setTimeout(resolve,0));
      }
      if (current !== state || state.browsing || state.page !== page || state.watch!==watch || state.review!==review) {
        const stale=frame.tap?.attempt ? frame.tap : frame.write;
        if(stale?.attempt && !state.attempts.has(stale.attempt)) {
          state.attempts.add(stale.attempt);
          record(state,{...stale,id:stale.attempt,identity:page.identity,owner,usb},"unsent");
        }
        return;
      }
      // Push updates arrive independently. Renew the lease and reconcile dropped events.
      state.demos.receive(frame);
      if(frame.streaming) wait=1200;
      if(state.version===before || frame.version===state.version) display(state,frame);
      if (choices) wait=180;
      if (review) {
        review.ack=frame.feedbackRevision;
        wait=review.ticket ? 220 : review.phase==="done" ? 780 : 300;
        if (review.ticket && frame.advance===review.ticket) {
          const live=sessionView(state);
          const snapshot=live?.surface==="session" && live.sessionId===state.sessionId && live.view;
          const next=snapshot && project(snapshot.input);
          if (next?.identity===review.next && !state.changing) {
            state.review=undefined;
            setPage(state,next);
          } else if(snapshot && review.action && !state.changing) {
            const fresh=nextControl(doc,snapshot,review);
            if(fresh && fresh.identity===review.next && fresh.button===review.action.button) {
              review.advancing={target:fresh.practice ? null : fresh.identity,deadline:Date.now()+90000};
              review.ticket=review.next=undefined;
              fresh.button.click();
            }
          }
          state.nextView=0;
          wait=20;
        }
      }
      if (frame.askBusy) wait=100;
      if (frame.needDemo) wait=Math.min(wait,50);
      // No awaited database/export work between receiving a tablet action and applying it.
      if(frame.bookPending)wait=Math.min(wait,80);
      if (frame.write) submitIntent(state,page,writing,frame.write,()=>{
        if (!writing || state.changing) return;
        const latest=sessionView(state);
        const input=latest?.surface==="session" && latest.sessionId===state.sessionId && latest.view.input;
        const fresh=input && project(input);
        state.nextView=0;
        wait=50;
        if(fresh?.identity===page.identity) return state.writing.apply(doc,fresh,input,frame.write,state.version);
      });
      if (frame.tap) submitIntent(state,page,choices,frame.tap,()=>{
        if (!choices || frame.tap.token!==choices.token || (frame.tap.version && frame.tap.version!==state.version)) return;
        const live=sessionView(state);
        const input=live?.surface==="session" && live.sessionId===state.sessionId && live.view.input;
        const fresh=input && project(input);
        state.nextView=0;
        wait=30;
        if (fresh?.identity===page.identity && !state.changing)
          return state.choices.apply(doc,fresh,input,frame.tap);
      });
    } catch (error) {
      if (current !== state) return;
      const reason = String(error.message || error);
      const busy = /正在恢复|等待抬笔|保存中/.test(reason);
      if(!busy) {state.choices.reset();state.writing.reset();}
      wait = busy ? 160 : 1400;
      show(busy ? "正在同步" : "未同步 · 自动重试", reason + (busy ? "" : "。同步成功前会暂停提交。"),busy ? undefined : false);
    } finally {
      if (current === state && owner===state.owner && !state.browsing) state.timer = setTimeout(() => update(state),wait);
    }
  }

  // A preview is never a submission cache. Recheck the page after each full PNG pull.
  async function readOriginal(state,id) {
    if (!state.loaded || state.changing || !state.version) throw new Error("请等待本题同步完成");
    const binding = state.binding, before = state.version;
    const frame = await ctx.call("exchange",{op:"read",owner:state.owner,identity:id,course:state.course,known:"",usb:state.usb,figureId:state.figure?.id});
    const view = sessionView(state);
    if (state !== current || state.binding !== binding || state.page?.identity !== id ||
        (!state.review && (view?.surface !== "session" || project(view.view.input)?.identity !== id)))
      throw new Error("平板联动或题目已切换，请重新检查");
    if (state.version !== before && state.version !== frame.version)
      throw new Error("笔迹已更新，请抬笔后重试");
    if (frame.count && !frame.png) throw new Error("未收到完整的手写稿，请重试");
    return frame;
  }

  function open(top,course,usb=false,release,dock) {
    const view = top.readContext();
    if (view?.surface !== "session") return;
    if (current) {
      const same = current.target === top.surfaceTarget;
      close(current,true);
      if (same) return;
    }
    if(course && view.sessionId!==course.id)return;
    const state = current = {owner:crypto.randomUUID(), watch:crypto.randomUUID(), target:top.surfaceTarget, sessionId:view.sessionId, usb,course,release,
      session:new PanelSession(view,identity),binding:0,attempts:new Set(),writing:new WritingBridge(),choices:new ChoiceBridge(),controller:new AbortController(), version:"", sent:"", launch:!course, nextView:0, page:project(view.view.input)};
    try {
      const specification={
        title:"平板手写", onClose:() => close(state,true),
        content(root, signal) {
          state.session.attach(root);
          const ui = state.ui = createPreview(root,() => close(state,true),()=>{
            state.launch=true;
            changeBinding(state);
            ui.reset();
            state.version="";
            state.usb=!state.usb;
            return state.usb;
          },()=>readOriginal(state,state.page.identity),()=>pictureContext(state),
            (items,valid)=>changePicture(state,items,valid),(paired,setMode)=>{
              clearTimeout(state.timer);
              state.browsing=true;
              changeBinding(state);
              return {owner:state.owner,usb:state.usb,paired,launch:true,
                call:input=>ctx.call("exchange",input),
                markdown:(root,text,signal)=>ctx.ui.mountMarkdown(root,{text},{signal}),
                finish(usb,resume) {
                  if (current!==state) return;
                  if(!resume || usb!==state.usb)state.owner=crypto.randomUUID();
                  state.usb=usb;
                  setMode(usb);
                  state.browsing=false;
                  state.version="";
                  state.nextView=0;
                  state.launch=true;
                  if(state.review) state.review.ack=undefined;
                  ui.reset();
                  void update(state);
                }};
            },async input=>{
              const result=await ctx.call("exchange",{op:"lan",...input});
              state.paired=result.paired;
              if(current===state && input.action==="usbApp") {
                state.launch=true;
                state.loaded=false;
                state.version="";
                state.preview=undefined;
                changeBinding(state);
                ui.reset();
              }
              if(current===state && ["invite","mode","confirm","forget","auto","forgetAuto","irohOn","irohOff","irohForget"].includes(input.action)) {
                state.usb=false;
                changeBinding(state);
                state.version="";
                state.preview=undefined;
                state.nextView=0;
                state.launch=true;
                ui.reset();
                ui.connection(result);
              }
              return result;
            },(slot,text)=>ctx.ui.mountMarkdown(slot,{text},{signal}),!!course);
          state.demos=new DemoShelf(root);
          void ctx.call("exchange",{op:"status",usbOnly:course && usb}).then(info=>{state.paired=info?.paired;ui.connection(info||{});}).catch(()=>{});
          return () => {
            ui.dispose();
            queueMicrotask(() => { if (signal.aborted && state.ui === ui) close(state,true); });
          };
        }
      };
      if(dock) {
        state.panel=dock;
        dock.cleanup=specification.content(dock.root,dock.signal);
      } else state.panel=ctx.ui.openSidePanel(state.target,specification,{signal:state.controller.signal});
      controls.get(state.target)?.button.setAttribute("aria-pressed","true");
      void update(state);
    } catch (error) { close(state); throw error; }
  }

  const removeItem = ctx.registerTopBarItem({
    // A launcher only. The host can move it to More or unmount it at any time.
    id:"tablet", label:"平板手写", width:36, sessions:["teaching","practice"],
    mount(root, top) {
      const button = root.ownerDocument.createElement("button");
      button.className = "lh-usb-open";
      button.type = "button";
      button.textContent = "手写";
      button.title = "平板手写";
      button.setAttribute("aria-label","平板手写");
      button.setAttribute("aria-pressed",String(current?.target === top.surfaceTarget));
      button.onclick = () => open(top);
      controls.set(top.surfaceTarget,{button,top});
      if (current?.target === top.surfaceTarget) current.nextView = 0;
      root.append(button);
      return () => {
        if (controls.get(top.surfaceTarget)?.top === top) controls.delete(top.surfaceTarget);
        button.remove();
      };
    }
  });

  const removeInterceptor = ctx.registerSubmissionInterceptor({
    id:"tablet-thinking",
    hasPendingInput(target) {
      if (current && current.target===target.surfaceTarget) current.session.remember(target);
      return !!current?.preview && current.sent !== current.version &&
        current.target === target.surfaceTarget && current.page?.identity === identity(target) &&
        (target.type === "thinking" || (target.type==="answer" && target.question.mode==="text" &&
         (current.preview.roles?.final>0 || current.preview.roles?.draft>0)));
    },
    async intercept(input, context) {
      const state = current;
      const id = identity(context);
      if (!state || state.target !== context.surfaceTarget || state.sessionId !== context.sessionId || !id) return;
      if (state.browsing) throw new Error("请先关闭项目笔记，等待本题同步后提交");
      if (state.page?.identity !== id) throw new Error(state.review ?
        "平板还在显示上一题反馈，请在平板点「下一题」后再提交" : "题目切换中，请等待平板同步或退出联动");
      // Read-only final check. A submission must never select a page or use a stale cached image.
      if(state.submitting) throw Error("本题正在提交，请勿重复操作");
      const intent=state.intent;
      let frame;
      state.submitting=true;
      try {
        if(intent && !matchesIntent(intent,input))throw Error("答案或把握度已改变，请核对后重新提交");
        frame = await readOriginal(state,id);
        context.signal.throwIfAborted();
        if(intent && (intent.identity!==id || intent.version!==frame.version || intent.count!==frame.count))
          throw Error("笔迹已经改变，请核对后重新提交");
      } catch(error) {
        if(intent) record(state,intent,"unsent");
        throw error;
      } finally {
        state.submitting=false;
        if(state.intent===intent)state.intent=undefined;
      }
      const attempt=intent || {id:crypto.randomUUID(),identity:id,version:frame.version,count:frame.count,
        owner:state.owner,usb:state.usb};
      const submitted=state.page;
      const review=startReview(submitted,context,input);
      const prepared=state.prepared={signal:context.signal,until:Date.now()+12000};
      context.onAccepted(() => {
        record(state,attempt,"accepted");
        if(state.prepared===prepared) state.prepared=undefined;
        if (current!==state || state.owner!==attempt.owner || state.page?.identity!==id) return;
        state.review=review;
        state.nextView=0;
        state.choices.reset();
        setPage(state,submitted);
      });
      if (!frame.count || state.sent === frame.version) return;
      context.onAccepted(() => {
        if (current === state && state.page?.identity === id) {
          state.sent = frame.version;
          ctx.refreshSubmissions();
        }
      });
      if(input.type==="answer" && context.question.mode==="text" && (frame.roles?.final || frame.roles?.draft) &&
          !input.answer.text?.trim() && !input.answer.images.length) {
        return {...input,answer:{...input.answer,images:[{type:"image",mimeType:"image/png",data:frame.png}]}};
      }
      return attach(input,frame.png,frame.roles);
    }
  });
  // In split-screen the launcher may never have mounted. Ask the host for
  // the *current* surface and mount there only if the session matches.
  let pendingDock;
  const companion=ctx.registerSidePanel?.({
    id:"tablet-lesson",title:"平板手写",
    mount(root,view) {
      const dock=pendingDock;
      if(!dock || current || view.surface!=="session" || view.sessionId!==dock.course.id) {
        queueMicrotask(()=>dock?.handle?.dispose());
        return;
      }
      pendingDock=undefined;
      dock.root=root;
      dock.signal=view.signal;
      open({surfaceTarget:view.surfaceTarget,readContext:()=>view},dock.course,dock.usb,dock.release,dock);
      return ()=>dock.cleanup?.();
    }
  });
  const cancelDock=()=>{const old=pendingDock;pendingDock=undefined;old?.dispose();};
  const stopWindow=studyWindow(ctx,{
    busy:()=>!!current && (!current.course || !!(current.browsing || current.intent || current.prepared || current.submitting)),
    detach:()=>{cancelDock();if(current?.course)close(current);},
    attach(id,pass,usb,runToken,release) {
      if(current?.course && current.course.runToken!==runToken)close(current);
      if(current || pendingDock?.course.runToken===runToken && Date.now()<pendingDock.until)return;
      cancelDock();
      const course={pass,id,runToken};
      for(const {top} of controls.values()) {
        const view=top.readContext();
        if(view?.sessionId===id){open(top,course,usb,release);return;}
      }
      if(companion) {
        const dock=pendingDock={course,usb,release,until:Date.now()+2500,dispose(){this.handle?.dispose();}};
        dock.handle=companion.open();
      }
    },
    live(id) {
      if(current?.course && current.sessionId===id)return current.courseLive;
    }
  });
  return () => { stopWindow();cancelDock();if (current) close(current);companion?.dispose();unsubscribe?.();resync?.();removeInterceptor(); removeItem(); };
}

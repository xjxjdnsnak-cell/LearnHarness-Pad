import { extractFigures, composeFigures, prepareFigure, picker } from "./figures.js";
import { choiceLayout, ChoiceBridge } from "./choices.js";
import { startReview, updateReview, feedbackPacket } from "./feedback.js";
import { WritingBridge } from "./writing.js";
import { notebook } from "./notebook.js";
import { pairing } from "./pairing.js";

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
  let prompt;
  const layout=choiceLayout(input);
  if (input.type === "answer") {
    const q = input.question;
    const choices = q.mode === "text" ? [] : q.options.map((opt,i) =>
      (layout ? String.fromCharCode(65+i) : i+1) + ". " + opt.label + (opt.description ? "  " + opt.description : ""));
    prompt = [q.question,q.context,...choices].filter(Boolean).join("\n");
  } else if (input.type === "plugin-question-answer") prompt = input.input.question;
  else prompt = input.problem.statement;
  if (typeof prompt === "string" && prompt.trim()) {
    const result=extractFigures(prompt,input.sessionId);
    return {identity:id,prompt:result.prompt,layout,...(result.sources.length ? {sources:result.sources} : {})};
  }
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

function createPreview(root, stop, changeTransport, read, getContext, choose, beginNotes, configure) {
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
  const status = add("strong",header,"正在连接平板…");
  const exit = add("button",header,"退出联动");
  exit.type = "button";
  exit.onclick = stop;
  const mode = add("button",panel,"切换到 USB");
  mode.type = "button";
  mode.hidden = true;
  mode.onclick = () => {
    mode.textContent = changeTransport() ? "切换到直连" : "切换到 USB";
    status.textContent = "正在切换…";
  };
  const setup=pairing(add,panel,configure);
  const row=panel.querySelector(".lh-local-row");
  row.append(mode);
  const prompt = add("p",panel);
  const pictures = picker(add,panel,getContext,choose);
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
  const note = add("footer",panel,"提交时附到「你的思考」。退出联动后只提交电脑上的内容。");
  const disposeNotes=notebook(add,panel,header,()=>beginNotes(!mode.hidden,usb=>{
    mode.textContent=usb?"切换到直连":"切换到 USB";
  }));
  return {
    paired() { mode.hidden = false; },
    connection(info) {
      setup.show(info);
      mode.hidden=!info.paired;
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
    show(text, title, png, message, connected = false, detail = "") {
      status.title=detail;
      status.classList.toggle("connected",connected);
      ready = connected && !!png;
      if (!connected) {
        if (dialog.open) dialog.close();
        clear();
      } else if (version && version !== png?.version) invalidate();
      enabled();
      // USB already returns a flattened PNG. Never cover it with the empty background.
      live.draw({},png);
      status.textContent = text;
      breakdown.textContent=roleSummary(png?.roles)+(png?.roles?.draft && !png.roles.final
        ? "。可直接提交，AI 将结合答案和草稿判断。" : "");
      prompt.textContent = title || "";
      prompt.hidden = !title;
      image.hidden = live.active() || !png;
      hint.hidden = live.active() || !!png;
      hint.textContent = message || "在平板上写下你的思路";
      if (!png) warning.textContent = "";
      if (png && image.dataset.version !== png.version) {
        image.src = png.svg ? "data:image/svg+xml;base64,"+png.svg : "data:image/png;base64,"+png.data;
        image.dataset.version = png.version;
      }
      if (!png) { image.removeAttribute("src"); delete image.dataset.version; }
      note.textContent = ((png || live.active()) && message) || "提交时附到「你的思考」。退出联动后只提交电脑上的内容。";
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

export function activate(ctx) {
  let current;
  const controls = new Map();
  function close(state) {
    if (current !== state) return;
    current = undefined;
    clearTimeout(state.timer);
    state.controller.abort();
    state.panel?.dispose();
    controls.get(state.target)?.button.setAttribute("aria-pressed","false");
    ctx.refreshSubmissions();
    void ctx.call("exchange",{ op:"end", panelClosed:true,owner:state.owner, usb:state.usb }).catch(() => {});
  }

  function changeBinding(state) {
    state.binding++;
    state.choices.reset();
    state.watch=crypto.randomUUID();
  }

  function setPage(state, page) {
    if (page?.identity !== state.page?.identity) {
      changeBinding(state);
      state.ui?.reset();
      state.preview = undefined;
      state.version = "";
      state.sent = "";
      state.loaded = false;
      state.figure = null;
      state.figureError = "";
      state.page = page;
      state.ui?.show("正在切换题目…",page?.prompt,undefined,"等待平板同步本题");
      ctx.refreshSubmissions();
    } else state.page = page;
  }

  function display(state,frame) {
    if(state.version!==frame.version) {
      state.preview=frame.count ? {version:frame.version,data:frame.png,svg:frame.svg,box:frame.box,roles:frame.roles} : undefined;
      state.version=frame.version;
      ctx.refreshSubmissions();
    }
    const sent=state.sent===frame.version;
    state.ui?.picture(true,state.figure);
    const path=frame.direct ? frame.direct+(["加密中继","iroh"].includes(frame.direct)?"":" 直连")+(Number.isFinite(frame.rtt) ? " · "+frame.rtt+" ms" : "") :
      frame.wireless ? "无线" : "USB";
    state.ui?.show(sent ? "已随答案提交" : "已连接 · " + frame.count + " 笔",
      state.page?.prompt,state.preview,!controls.has(state.target) ? "请展开顶部更多菜单刷新题目，或加宽窗口以自动跟随" :
      state.review?.next ? "平板正在显示上题反馈，请在平板点「下一题」继续。" :
      sent ? "本次手写稿已提交。继续书写可更新草稿。" : state.figureError ||
        (state.figure && !frame.count ? "已同步题图，写下批注后会连同题图一起提交" : ""),true,path);
  }

  const unsubscribe=ctx.onNotification?.(({topic,data})=>{
    const state=current;
    if(topic!=="ink" || !state?.page || state.usb || data?.watch!==state.watch) return;
    if(data.reset) {
      changeBinding(state);
      state.ui?.reset();
      state.ui?.picture(false,state.figure);
      state.ui?.show("无线重连中",state.page.prompt,state.preview,"等待重新同步，暂时无法提交");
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
    const view=controls.get(state.target)?.top.readContext();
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
      state.ui?.show("正在同步题图…",state.page.prompt,undefined,"正在等待平板确认底图");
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
    const show = (title, message) => state.ui?.show(title,state.page?.prompt,state.preview,message);
    try {
      const control = controls.get(state.target);
      const top = control?.top;
      // The host takes a full immutable session snapshot on read. Don't clone
      // long histories at the (faster) ink preview rate.
      const view = top && Date.now() >= state.nextView ? top.readContext() : undefined;
      if (view?.surface === "session" && view.sessionId === state.sessionId) {
        const snapshot=view.view;
        const candidate=project(snapshot.input);
        if (state.review && snapshot.transcript) {
          const review=state.review;
          const action=!candidate && nextControl(control.button.ownerDocument,snapshot,review);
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
        } else setPage(state,candidate);
        state.nextView = Date.now() + (state.review && (snapshot.busy || state.review.advancing) ? 300 : 900);
      }
      if (!state.page) {
        wait = 800;
        show("等待题目", top ? "打开一道可作答的题目后会自动连接" : "请在顶部更多菜单中打开平板手写");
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
      const choices=state.choices.offer(control?.button.ownerDocument,review ? undefined : page);
      const doc=control?.button.ownerDocument;
      const liveInput=!review && !choices && top?.readContext();
      const editable=liveInput?.surface==="session" && liveInput.sessionId===state.sessionId && liveInput.view.input;
      const writing=state.writing.offer(doc,page,editable && project(editable)?.identity===page.identity ? editable : undefined);
      const frame = await ctx.call("exchange", {op:"sync", owner:state.owner, identity:page.identity,
        prompt:page.prompt,figureId:state.figure?.id,known,launch,usb,choices,feedback,writing,
        watch:ctx.onNotification && !usb ? watch : undefined});
      if (current !== state || state.browsing || state.page !== page || state.watch!==watch || state.review!==review) return;
      // Push updates arrive independently. Renew the lease and reconcile dropped events.
      if(frame.streaming) wait=1200;
      if(state.version===before || frame.version===state.version) display(state,frame);
      if (choices) wait=180;
      if (review) {
        review.ack=frame.feedbackRevision;
        wait=review.ticket ? 220 : review.phase==="done" ? 780 : 300;
        if (review.ticket && frame.advance===review.ticket) {
          const live=controls.get(state.target)?.top.readContext();
          const snapshot=live?.surface==="session" && live.sessionId===state.sessionId && live.view;
          const next=snapshot && project(snapshot.input);
          if (next?.identity===review.next && !state.changing) {
            state.review=undefined;
            setPage(state,next);
          } else if(snapshot && review.action && !state.changing) {
            const fresh=nextControl(control.button.ownerDocument,snapshot,review);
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
      // Only 0.16+ tablets explicitly advertise idle in-session note exchange.
      // One incremental transfer per idle slot, never switch the active paper.
      if(frame.background && !frame.askBusy && !frame.tap && !frame.advance && !frame.write &&
         known===frame.version && (Date.now()>=(state.notePoll||0) || frame.retry!==state.retry)) {
        state.retry=frame.retry;
        state.notePoll=Date.now()+5000;
        try {
          const result=await ctx.call("exchange",{op:"notes",background:true,owner:state.owner,usb});
          if(result?.pending) state.notePoll=Date.now()+700;
        } catch { state.notePoll=Date.now()+10000; }
      }
      if (writing && frame.write && controls.get(state.target)===control && !state.changing) {
        const latest=top.readContext();
        const input=latest?.surface==="session" && latest.sessionId===state.sessionId && latest.view.input;
        const fresh=input && project(input);
        if(fresh?.identity===page.identity) state.writing.apply(doc,fresh,input,frame.write,state.version);
        state.nextView=0;
        wait=50;
      }
      if (choices && frame.tap?.token===choices.token && (!frame.tap.version || frame.tap.version===state.version)) {
        const live=controls.get(state.target)?.top.readContext();
        const input=live?.surface==="session" && live.sessionId===state.sessionId && live.view.input;
        const fresh=input && project(input);
        if (fresh?.identity===page.identity && !state.changing && controls.get(state.target)===control) {
          state.choices.apply(control.button.ownerDocument,fresh,input,frame.tap);
        }
        state.choices.reset();
        state.nextView=0;
        wait=30;
      }
    } catch (error) {
      if (current !== state) return;
      state.choices.reset();
      const reason = String(error.message || error);
      const busy = /正在恢复|等待抬笔|保存中/.test(reason);
      wait = busy ? 160 : 1400;
      show(busy ? "正在同步" : "未同步 · 自动重试", reason + (busy ? "" : "。同步成功前会暂停提交。"));
    } finally {
      if (current === state && owner===state.owner && !state.browsing) state.timer = setTimeout(() => update(state),wait);
    }
  }

  // A preview is never a submission cache. Recheck the page after each full PNG pull.
  async function readOriginal(state,id) {
    if (!state.loaded || state.changing || !state.version) throw new Error("请等待本题同步完成");
    const binding = state.binding, before = state.version;
    const frame = await ctx.call("exchange",{op:"read",owner:state.owner,identity:id,known:"",usb:state.usb,figureId:state.figure?.id});
    const view = controls.get(state.target)?.top.readContext();
    if (state !== current || state.binding !== binding || state.page?.identity !== id ||
        (view && (view.surface !== "session" || project(view.view.input)?.identity !== id)))
      throw new Error("平板联动或题目已切换，请重新检查");
    if (state.version !== before && state.version !== frame.version)
      throw new Error("笔迹已更新，请抬笔后重试");
    if (frame.count && !frame.png) throw new Error("未收到完整的手写稿，请重试");
    return frame;
  }

  function open(top) {
    const view = top.readContext();
    if (view?.surface !== "session") return;
    if (current) {
      const same = current.target === top.surfaceTarget;
      close(current);
      if (same) return;
    }
    const state = current = {owner:crypto.randomUUID(), watch:crypto.randomUUID(), target:top.surfaceTarget, sessionId:view.sessionId, usb:false,
      binding:0,writing:new WritingBridge(),choices:new ChoiceBridge(),controller:new AbortController(), version:"", sent:"", launch:true, nextView:0, page:project(view.view.input)};
    try {
      state.panel = ctx.ui.openSidePanel(state.target, {
        title:"平板手写", onClose:() => close(state),
        content(root, signal) {
          const ui = state.ui = createPreview(root,() => close(state),()=>{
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
                finish(usb) {
                  if (current!==state) return;
                  state.owner=crypto.randomUUID();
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
            });
          void ctx.call("exchange",{op:"status"}).then(info=>ui.connection(info||{})).catch(()=>{});
          return () => {
            ui.dispose();
            queueMicrotask(() => { if (signal.aborted && state.ui === ui) close(state); });
          };
        }
      },{signal:state.controller.signal});
      controls.get(state.target)?.button.setAttribute("aria-pressed","true");
      void update(state);
    } catch (error) { close(state); throw error; }
  }

  const removeItem = ctx.registerTopBarItem({
    // The host guarantees 36px even after the companion panel narrows the page.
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
      return !!current?.preview && current.sent !== current.version &&
        current.target === target.surfaceTarget && current.page?.identity === identity(target) &&
        (target.type === "thinking" || (target.type==="answer" && target.question.mode==="text" && current.preview.roles?.final>0));
    },
    async intercept(input, context) {
      const state = current;
      const id = identity(context);
      if (!state || state.target !== context.surfaceTarget || state.sessionId !== context.sessionId || !id) return;
      if (state.browsing) throw new Error("请先关闭项目笔记，等待本题同步后提交");
      if (state.page?.identity !== id) throw new Error(state.review ?
        "平板还在显示上一题反馈，请在平板点「下一题」后再提交" : "题目切换中，请等待平板同步或退出联动");
      // Read-only final check. A submission must never select a page or use a stale cached image.
      const frame = await readOriginal(state,id);
      context.signal.throwIfAborted();
      const submitted=state.page;
      const review=startReview(submitted,context);
      context.onAccepted(() => {
        if (current!==state) return;
        state.review=review;
        state.nextView=0;
        state.choices.reset();
        setPage(state,submitted);
        if (submitted.layout || context.type==="thinking" || context.type==="answer")
          void ctx.call("exchange",{op:"receipt",owner:state.owner,identity:id,usb:state.usb}).catch(()=>{});
      });
      if (!frame.count || state.sent === frame.version) return;
      context.onAccepted(() => {
        if (current === state && state.page?.identity === id) {
          state.sent = frame.version;
          ctx.refreshSubmissions();
        }
      });
      if(input.type==="answer" && context.question.mode==="text" && frame.roles?.final &&
          !input.answer.text?.trim() && !input.answer.images.length) {
        return {...input,answer:{...input.answer,images:[{type:"image",mimeType:"image/png",data:frame.png}]}};
      }
      return attach(input,frame.png,frame.roles);
    }
  });
  return () => { if (current) close(current); unsubscribe?.();resync?.();removeInterceptor(); removeItem(); };
}

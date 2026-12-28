// Read only LearnHarness's already rendered, sandboxed single-file artifacts.
// Never traverse the iframe, evaluate it in the plugin, or fetch an external URL.
export function lessonDemos(doc) {
  if (!doc) return [];
  return [...doc.querySelectorAll('[data-testid="demo-card"] iframe[data-testid="demo-iframe"][srcdoc]')]
    .filter(el=>el.getAttribute("sandbox")?.trim()==="allow-scripts" &&
      !el.hasAttribute("src") && !el.closest('[hidden],[inert],[aria-hidden="true"],[data-right-panel-entry],dialog'))
    .map(el=>({el,title:(el.title || el.getAttribute("title") || "互动演示").trim().slice(0,120) || "互动演示",
      html:el.getAttribute("srcdoc")})).filter(item=>item.html?.trim());
}

// Advertise a small label on each heartbeat. Only a requesting Pad receives
// the actual document, once per revision. Older tablets never request a body.
export class DemoShelf {
  constructor(root) {
    const doc=this.doc=root.ownerDocument;
    this.box=doc.createElement("section");
    this.box.className="lh-pad-demo";
    this.box.hidden=true;
    this.caption=doc.createElement("strong");
    this.caption.textContent="互动演示";
    this.status=doc.createElement("span");
    this.title=doc.createElement("div");
    this.select=doc.createElement("select");
    this.select.setAttribute("aria-label","同步到平板的互动演示");
    this.box.append(this.caption,this.status,this.title,this.select);
    const before=root.querySelector(".lh-paper-question");
    before?.before(this.box);
    this.select.onchange=()=>this.choose(this.list[Number(this.select.value)]);
    this.list=[];
  }
  choose(item) {
    this.need=undefined;
    this.active=item;
    this.box.hidden=!item;
    if (!item) { this.label=undefined; return; }
    this.title.textContent=item.title;
    this.select.selectedIndex=this.list.indexOf(item);
    this.title.hidden=this.list.length>1;
    this.select.hidden=!this.title.hidden;
    this.label={id:crypto.randomUUID(),title:item.title};
    // Leave room for the question, ink metadata and embedded image on USB.
    if (JSON.stringify(item.html).length>320000) this.label.large=true;
    this.status.textContent=this.label.large?"内容较大，请在电脑查看":"等待平板";
  }
  refresh() {
    const list=lessonDemos(this.doc);
    if (list.length===this.list.length && list.every(({el,title,html},i)=>
      el===this.list[i].el && title===this.list[i].title && html===this.list[i].html)) return;
    this.list=list;
    this.select.replaceChildren(...list.map((item,i)=>{
      const option=this.doc.createElement("option");
      option.value=String(i);
      option.textContent=item.title;
      return option;
    }));
    this.choose(list.at(-1));
  }
  offer() {
    if (!this.label || !this.active.el.isConnected) return;
    if (!this.label.large && this.need===this.label.id) return {...this.label,html:this.active.html};
    return this.label;
  }
  receive(reply) {
    if (!this.label || this.label.large) return;
    this.need=reply?.needDemo;
    const text=!reply ? "等待平板" : reply.demoAck===this.label.id ? "平板已接收" : this.need===this.label.id ?
      "正在发送" : reply?.demoV1 ? "在平板点开" : "需平板 V0.22";
    if(this.status.textContent!==text) this.status.textContent=text;
  }
}

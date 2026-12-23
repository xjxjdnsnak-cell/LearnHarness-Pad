export function pairing(add,panel,configure) {
  const row=add("section",panel);
  row.className="lh-local-row";
  const toggle=add("button",row,"扫码配对");
  const label=add("span",row);
  const card=add("section",panel);
  card.className="lh-local-pair";
  card.hidden=true;
  const hint=add("div",card);
  const qr=add("div",card);
  qr.className="lh-local-code";
  const action=add("button",card,"显示配对码");
  const switcher=add("button",card);
  const forget=add("button",card,"解除局域网配对");
  const dismiss=add("button",card,"关闭");
  let info={},timer,disposed=false,confirmForget=false,busy=false;
  function show(next) {
    info=next;
    label.textContent=info.local ? (info.lan?"局域网 · 已配对":"局域网 · 待配对") :
      info.wide?"跨网直连":"无需公网 · 同一 Wi-Fi 或热点";
    toggle.textContent=info.lan?"管理配对":"扫码配对";
    switcher.hidden=info.local?!info.wide:!info.lan;
    switcher.textContent=info.local?"切换到跨网":"切换到局域网";
    forget.hidden=!info.lan;
    forget.textContent=confirmForget?"确认解除":"解除局域网配对";
    const scanning=!!info.expires;
    qr.hidden=!scanning || !!info.code;
    if(next.qr) qr.style.backgroundImage="url("+next.qr+")";
    if(!scanning) qr.style.backgroundImage="";
    hint.textContent=info.code?"核对平板上的数字 "+info.code+"。确认后绑定这台平板，替换原配对。":
      scanning?"平板点「连接电脑 → 扫码配对」 · 剩余 "+Math.max(0,Math.ceil((info.expires-Date.now())/1000))+" 秒":
      info.lan?"已绑定一台平板。换设备时请重新扫码。":"首次连接请用平板扫码，再在此处核对并确认。";
    action.textContent=info.code?"确认配对":scanning?"刷新二维码":"显示配对码";
    dismiss.textContent=scanning?"取消配对":"关闭";
  }
  async function run(input) {
    if(busy||disposed) return;
    clearTimeout(timer);
    busy=true;
    try {
      const next=await configure(input);
      if(disposed) return;
      confirmForget=false;
      show(next);
      if(input.action==="confirm") hint.textContent="配对完成 · 以后在同一局域网自动连接";
      if(input.action==="cancel") card.hidden=true;
    } catch(e) {hint.textContent=e.message || "请重试";}
    finally {
      busy=false;
      if(!disposed && !card.hidden && info.expires) timer=setTimeout(()=>run({action:"poll"}),850);
    }
  }
  toggle.onclick=()=>{
    if(!card.hidden) return dismiss.click();
    card.hidden=false;
    show(info);
    if(!info.lan && !info.wide) void run({action:"invite"});
  };
  action.onclick=()=>run(info.code?{action:"confirm",code:info.code}:{action:"invite"});
  dismiss.onclick=()=>run({action:"cancel"});
  switcher.onclick=()=>run({action:"mode",local:!info.local});
  forget.onclick=()=>{
    if(confirmForget) return run({action:"forget"});
    confirmForget=true;
    show(info);
  };
  return {show,dispose(){disposed=true;clearTimeout(timer);}};
}

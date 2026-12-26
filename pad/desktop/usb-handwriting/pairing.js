export function connectionLabel({direct,rtt,wireless}) {
  const via=direct ? direct+(["加密中继","iroh"].includes(direct)?"":" 直连") : wireless?"无线":"USB";
  return via+(direct && Number.isFinite(rtt)?" · "+rtt+" ms":"");
}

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
  const cross=add("button",card,"跨网扫码");
  const experiment=add("button",card,"iroh 实验扫码");
  const mode=add("button",card);
  const remove=add("button",card);
  const settings=add("details",card);
  add("summary",settings,"信令服务地址");
  const url=add("input",settings);
  url.type="url";
  url.placeholder="wss://…/signal";
  url.setAttribute("aria-label","跨网信令服务地址");
  const auto=add("button",card,"切换到自动直连");
  const legacy=add("button",card,"切换到原跨网连接");
  const switcher=add("button",card);
  const forget=add("button",card,"解除局域网配对");
  const unbind=add("button",card,"解除跨网扫码配对");
  const station=add("div",card);
  const usbLabel=add("label",card,"USB 应用 ");
  const usb=add("select",usbLabel);
  for(const [value,name] of [["auto","自动 · 优先 iroh 实验版"],["iroh","仅 iroh 实验版"],["original","仅原版"]])
    add("option",usb,name).value=value;
  usb.onchange=()=>run({action:"usbApp",value:usb.value});
  const dismiss=add("button",card,"关闭");
  let info={},timer,disposed=false,confirmForget=false,busy=false;
  function show(next) {
    info=next;
    for(const option of usb.options)option.selected=option.value===(info.usbApp||"auto");
    usbLabel.hidden=!!info.code;
    station.textContent=(info.station?"本机 "+info.station+" · ":"")+"请在平板核对编号。新配对仅做题，允许笔记同步后也会传回收站。";
    if(!url.value)url.value=info.endpoint||"";
    label.textContent=info.experimental?(info.route||"iroh · 等待连接"):info.auto?"自动直连 · 同网优先":info.local ? (info.lan?"局域网 · 已配对":"局域网 · 待配对") :
      info.wide?"跨网直连":"无需公网 · 同一 Wi-Fi 或热点";
    toggle.textContent=info.iroh||info.lan||info.roaming?"管理配对":"扫码配对";
    switcher.hidden=info.local?!info.wide:!info.lan;
    switcher.textContent=info.local?"切换到跨网":"切换到局域网";
    forget.textContent=confirmForget==="lan"?"确认解除":"解除局域网配对";
    unbind.textContent=confirmForget==="cross"?"确认解除":"解除跨网扫码配对";
    const scanning=!!info.expires;
    auto.hidden=!info.roaming || info.auto || scanning;
    unbind.hidden=!info.roaming || scanning;
    legacy.hidden=!info.auto || !info.wide || scanning;
    forget.hidden=!info.lan || scanning;
    cross.hidden=settings.hidden=!!info.code;
    if(info.experimental||info.irohInvite){
      switcher.hidden=forget.hidden=auto.hidden=legacy.hidden=unbind.hidden=cross.hidden=settings.hidden=true;
    }
    action.hidden=!!((info.experimental||info.irohInvite)&&!info.code);
    experiment.hidden=!!info.code;
    mode.hidden=remove.hidden=!info.iroh||scanning;
    mode.textContent=info.experimental?"返回原连接方式":"启用 iroh";
    remove.textContent=confirmForget==="iroh"?"确认解除":"解除 iroh 配对";
    qr.hidden=!scanning || !!info.code || !!info.issue;
    if(next.qr) qr.style.backgroundImage="url("+next.qr+")";
    if(!scanning) qr.style.backgroundImage="";
    hint.textContent=info.issue?info.issue:info.code?"核对平板上的数字 "+info.code+"。确认后绑定这台平板，替换原配对。":
      scanning?(info.irohInvite?"iroh · 可经公共加密中继":info.cross?"跨网直连":"仅局域网")+" · 平板点「连接电脑 → 扫码配对」 · 剩余 "+Math.max(0,Math.ceil((info.expires-Date.now())/1000))+" 秒":
      info.experimental?"iroh 自动尝试直连，必要时通过公共节点转发加密数据。":info.auto?"优先使用局域网，跨网尝试 IPv6 或 IPv4 打洞。无法直连时不会经服务器转发。":
      info.lan?"已绑定一台平板。换设备时请重新扫码。":"首次连接请用平板扫码，再在此处核对并确认。";
    action.textContent=info.code?"确认配对":scanning&&!info.cross?"刷新局域网码":"局域网扫码";
    cross.textContent=info.cross?"刷新跨网码":"跨网扫码";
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
      if(input.action==="confirm") hint.textContent=next.experimental?"配对完成 · iroh 自动连接":next.auto?"配对完成 · 自动直连，局域网优先":"配对完成 · 以后在同一局域网自动连接";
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
    if(!info.iroh && !info.lan && !info.wide && !info.roaming) void run({action:"invite"});
  };
  experiment.onclick=()=>run({action:"irohInvite"});
  mode.onclick=()=>run({action:info.experimental?"irohOff":"irohOn"});
  remove.onclick=()=>{
    if(confirmForget==="iroh")return run({action:"irohForget"});
    confirmForget="iroh";
    show(info);
  };
  cross.onclick=()=>{
    if(!url.value.trim()){ settings.open=true;url.focus();hint.textContent="请输入跨网信令服务地址";return; }
    return run({action:"cross",url:url.value.trim()});
  };
  auto.onclick=()=>run({action:"auto"});
  legacy.onclick=()=>run({action:"mode",local:false});
  action.onclick=()=>run(info.code?{action:"confirm",code:info.code}:{action:"invite"});
  dismiss.onclick=()=>run({action:"cancel"});
  switcher.onclick=()=>run({action:"mode",local:!info.local});
  forget.onclick=()=>{
    if(confirmForget==="lan") return run({action:"forget"});
    confirmForget="lan";
    show(info);
  };
  unbind.onclick=()=>{
    if(confirmForget==="cross")return run({action:"forgetAuto"});
    confirmForget="cross";
    show(info);
  };
  return {show,dispose(){disposed=true;clearTimeout(timer);}};
}

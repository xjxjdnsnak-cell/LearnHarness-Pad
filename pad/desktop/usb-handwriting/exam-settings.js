// The platform's document reader is scoped to one explicitly picked File.
// Do not resolve graph paths or transmit folders, credentials or notes.
const roles={paper:"历年真题",mock:"模拟卷",teacher:"教师思考题 / 习题",homework:"作业 / 课后习题",scope:"考纲与范围",book:"教材 / 课件"};
const taskNames={theory:"理论",computation:"计算",proof:"证明",drawing:"绘图",table:"填表",data:"数据分析",units:"单位换算",choice:"自主选式"};
const forms={single:"单选",multiple:"多选",judgment:"判断",blank:"填空",short:"简答",calculation:"计算",
  proof:"证明",chart:"图表",composite:"综合",other:"其他"};
async function imagePage(file) {
  if(file.size>24*1024*1024)throw Error("图片过大，请按页导入");
  const bitmap=await createImageBitmap(file);
  try {
    const canvas=document.createElement("canvas");
    const scale=Math.min(1,2000/Math.max(bitmap.width,bitmap.height));
    canvas.width=Math.round(bitmap.width*scale); canvas.height=Math.round(bitmap.height*scale);
    const context=canvas.getContext("2d");
    context.fillStyle="#fff";context.fillRect(0,0,canvas.width,canvas.height);
    context.drawImage(bitmap,0,0,canvas.width,canvas.height);
    return canvas.toDataURL("image/jpeg",.91).split(",")[1];
  } finally {bitmap.close();}
}
export async function examDocument(file,documents,signal) {
  if(/\.(?:png|jpe?g|webp)$/i.test(file.name))
    return {name:file.name,image:await imagePage(file),notices:["图片题目由模型识别，请对照原图核对。"]};
  if(!documents?.toMarkdown)throw Error("请更新支持文档转换的 LearnHarness，或直接粘贴试题");
  const {markdown,notices}=await documents.toMarkdown(file,{signal});
  return {name:file.name,markdown,notices,pdf:/\.pdf$/i.test(file.name)};
}

export function examSettings(root,signal,call,documents) {
  const el=(parent,tag,text="")=>{
    const n=root.ownerDocument.createElement(tag);n.textContent=text;parent.append(n);return n;
  };
  const button=(parent,label,fn,primary=false)=>{
    const n=el(parent,"button",label);n.type="button";
    if(primary)n.className="primary";
    n.onclick=async()=>{
      n.disabled=true;
      try{await fn();}catch(e){report(e.message||"操作未完成，请检查资料");}
      finally{n.disabled=false;}
    };
    return n;
  };
  const line=(parent,label,type="text")=>{
    const l=el(parent,"label"), n=el(l,"input"); n.type=type; n.setAttribute("aria-label",label);
    if(type==="checkbox")el(l,"span",label);else n.placeholder=label;
    return n;
  };
  const options=(parent,label,items,initial)=>{
    const n=el(parent,"select");n.setAttribute("aria-label",label);
    for(const [id,t] of items){const option=el(n,"option",t);option.value=id;}
    if(initial!=null)n.value=initial;
    return n;
  };
  const box=el(root,"details");box.className="lh-exam";
  el(box,"summary","考试资料 · 试卷与习题");
  el(box,"p","资料只由你选择。点击分析后，所选内容会发给电脑当前的教学模型，按分段消耗额度。原文和分析保存在本机，不自动读取私人文件。");
  const alert=el(box,"p");alert.setAttribute("role","status");alert.hidden=true;
  const report=message=>{alert.textContent=message;alert.hidden=!message;};
  const body=el(box,"div");
  const api=(action,extra={})=>call({op:"papers",action,...extra});
  let active="",loaded=false,timer;
  signal.addEventListener("abort",()=>clearTimeout(timer),{once:true});
  const render=s=>{
    if(signal.aborted)return;
    loaded=true;
    body.replaceChildren();
    const form=el(body,"details");
    form.open=!s.courses.length;
    el(form,"summary","新建课程资料集");
    const name=line(form,"课程名，如高等数学");name.maxLength=60;
    const folder=options(form,"所属项目",[["","不放入文件夹"],...s.folders.map(f=>[f.id,f.name])]);
    button(form,"创建资料集",async()=>{
      const next=await api("create",{name:name.value,folder:folder.value});
      active=next.selected; report(""); render(next);
    });
    if(!s.authorized)el(body,"p","下方开启平板独立学习后，可将资料集开放给已授权平板。");
    if(!s.courses.length)return;
    const set=s.courses.find(c=>c.id===active)||s.courses[0];active=set.id;
    const scope={set:set.id};
    const select=options(body,"当前资料集",s.courses.map(c=>[c.id,c.name+" · "+(s.folders.find(f=>f.id===c.folder)?.name||
      (c.folder?"项目未授权":"未分类"))]),set.id);
    select.onchange=()=>{active=select.value;report("");render(s);};
    const share=line(body,"在这台已授权平板上使用此资料集和它的考试记录","checkbox");
    share.checked=set.enabled;share.disabled=!s.authorized;
    share.onchange=async()=>{
      share.disabled=true;
      try {render(await api("publish",{...scope,enabled:share.checked}));}
      catch(e){share.checked=!share.checked;share.disabled=false;report(e.message);}
    };
    el(body,"p","在平板新建学习任务时选同一项目，再选「考试」。平台只同步资料摘要和试题，不同步整份试卷。");
    for(const doc of set.docs)showDoc(body,set,doc);
    if(s.job && !s.job.finished) {
      report(s.job.note+" · "+s.job.done+"/"+s.job.total+" 段");
      button(body,"停止分析",async()=>render(await api("cancel",{job:s.job.id})));
      clearTimeout(timer);
      timer=setTimeout(async()=>{
        try{const next=await api("list");if(next.job?.finished)report(next.job.note);render(next);}
        catch {report("暂时无法查询进度，请重新打开设置核对，不会自动重发。");}
      },1200);
      return;
    }
    el(body,"h3","添加一份资料");
    const role=options(body,"资料用途",Object.entries(roles));
    const files=el(body,"input");files.type="file";files.accept=".pdf,.txt,.md,.csv,.png,.jpg,.jpeg,.webp";
    files.setAttribute("aria-label","选择试卷文件");
    el(body,"p","文字 PDF、UTF-8 文本或单页图片。扫描卷请按页导出图片。复杂公式、表格请核对原文。");
    const preview=el(body,"div");
    let pdf;
    files.onchange=async()=>{
      const file=files.files[0];
      pdf=undefined;preview.replaceChildren();submit.disabled=false;
      if(!file || !/\.pdf$/i.test(file.name))return;
      submit.disabled=true;
      report("正在本机提取 PDF 原文，尚未调用模型…");
      try {
        const data=await examDocument(file,documents,signal);
        if(file!==files.files[0] || signal.aborted)return;
        report("");
        for(const message of data.notices || [])el(preview,"p",message);
        el(preview,"p","对照原卷检查指数、分式和表格。可在此订正，请保留 --- Page n --- 页码行，未提取的图片请单独导入。");
        const raw=el(preview,"textarea");
        raw.rows=9;raw.value=data.markdown;raw.setAttribute("aria-label","核对 PDF 原文");
        const check=line(preview,"已核对原文、公式和题号","checkbox");
        pdf={data,raw,check};
        check.onchange=()=>{submit.disabled=!check.checked;};
        raw.oninput=()=>{submit.disabled=true;check.checked=false;};
      } catch(e) {
        if(file===files.files[0])report((e.message||"未读到原文")+"。请改用图片或粘贴，未调用模型。");
      }
    };
    const paste=el(body,"details");el(paste,"summary","或粘贴习题与范围");
    const title=line(paste,"资料名称");
    const text=el(paste,"textarea");text.rows=5;text.placeholder="按原题分行，保留题号和分值";
    const prefer=line(body,"主要依据这份资料的难度和题型","checkbox");
    const submit=button(body,"用当前模型分析",async()=>{
      const file=files.files[0];
      if(!file && (!title.value.trim()||!text.value.trim()))throw Error("请选择文件或填写资料名称与正文");
      if(file && text.value.trim())throw Error("一次分析一份资料，请保留文件或粘贴内容中的一项");
      const name=file?.name||title.value.trim();
      const replace=set.docs.some(d=>d.name===name);
      if(replace && !confirm("已存在同名资料。分析成功后替换，旧考试记录仍保留。继续吗？"))return;
      report("正在读取和定位原文…");
      const data=pdf?{...pdf.data,checked:pdf.check.checked,markdown:pdf.raw.value,
        notices:[...pdf.data.notices,...(pdf.data.markdown!==pdf.raw.value?["原文经手动校正"]:[])]}
        :file?await examDocument(file,documents,signal):{name,markdown:text.value};
      if(signal.aborted)return;
      const next=await api("upload",{...scope,...data,role:role.value,preferred:prefer.checked,replace,consent:true});
      report(next.notice || next.job?.note);render(next);
    },true);
    submit.title="首次按段分析，重复资料使用本地缓存";
    if(s.job?.finished && s.job.course===active && !alert.textContent)report(s.job.note);
  };
  function showDoc(parent,set,d) {
    const row=el(parent,"details"),payload={set:set.id,doc:d.id};
    const {stats}=d;
    const state=d.image && !d.verified?"待核对":d.issues?"部分可用":"已分析";
    el(row,"summary",d.name+" · "+roles[d.role]+" · "+state+(d.n?" · "+d.n+" 题":"")+(d.preferred?" · 主要":""));
    if(d.summary)el(row,"p",d.summary);
    if(stats.n) {
      for(const [title,data] of [["章节",stats.chapters],["组合",stats.combinations],["原文用语",stats.styles],["题目要求（可重叠）",stats.tasks]]) {
        if(data.length)el(row,"p",title+"  "+data.map(([k,n])=>(taskNames[k]||k)+" ×"+n).join("、"));
      }
      el(row,"p","次数和分值仅限本份已定位题目，不能推断多年考频。章节、方法和难度均为估计。");
    }
    for(const notice of d.notices)el(row,"p",notice);
    const detail=el(row,"div");
    button(row,"查看原题与依据",async()=>{
      const data=await api("inspect",payload);
      detail.replaceChildren();
      if(data.image) {
        const img=el(detail,"img");img.alt="导入图片";
        img.src=(data.image.startsWith("/9j/")?"data:image/jpeg;base64,":"data:image/png;base64,")+data.image;
      }
      for(const {facts:f,estimate:e,notes} of data.questions) {
        el(detail,"h3","第 "+f.page+" 页"+(f.line?" · 第 "+f.line+" 行":"")+(f.no?" · "+f.no:"")+" · "+
          forms[e.form]+" · "+(f.marks!=null?f.marks+" 分":"分值不详"));
        el(detail,"pre",f.raw);
        if(f.answer)el(detail,"p","资料另附答案  "+f.answer.raw);
        el(detail,"p","推断  "+[e.chapter,e.topics.join("、"),e.conditions,e.target,e.method,e.steps.join(" → "),e.pitfalls.join("、"),notes].filter(Boolean).join("\n"));
        el(detail,"p","估计（0～4）  "+["依赖","选式","隐含条件","运算","推理","数据","图表","易错条件"].map((k,i)=>k+e.difficulty[i]).join(" · "));
      }
      for(const e of data.evidence)el(detail,"pre","第 "+e.page+" 页 · "+e.use+"\n"+e.raw);
      if(d.image && !d.verified)button(detail,"已对照原图，确认识别准确",async()=>render(await api("verify",payload)),true);
    });
    if(d.n)button(row,d.preferred?"取消主要依据":"设为主要依据",async()=>render(await api("prefer",{...payload,preferred:!d.preferred})));
    button(row,"移除资料",async()=>{
      if(confirm("从资料集中移除「"+d.name+"」及本机分析？已做试题仍可回看，使用它的旧任务不再生成新题。"))
        render(await api("remove",payload));
    });
  }
  box.ontoggle=()=>{if(box.open && !loaded)void api("list").then(render).catch(e=>report(e.message));};
  return ()=>{
    if(box.open)void api("list").then(render).catch(e=>report(e.message));
    else loaded=false;
  };
}

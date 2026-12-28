import { test } from "node:test";
import { mkdtemp, rm } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";
import { extractFigures, sessionFigures } from "./usb-handwriting/figures.js";
import { execFileSync } from "node:child_process";
import assert from "node:assert/strict";
import { parseHTML } from "linkedom";
import { setTimeout as wait } from "node:timers/promises";
import { activate, project, printedStem, identity, attach, nextControl } from "./usb-handwriting/main.js";
import { ChoiceBridge } from "./usb-handwriting/choices.js";
import { PanelSession } from "./usb-handwriting/session.js";
import { DemoShelf, lessonDemos } from "./usb-handwriting/demos.js";
import { demoPacket, deferDemoForFigure } from "./usb-handwriting/demo-packet.cjs";
import { startReview, updateReview, feedbackPacket } from "./usb-handwriting/feedback.js";
import { projectView } from "../../src/core/view.ts";
import { activate as backend } from "./usb-handwriting/backend.cjs";
import { preparePluginSubmission, preparePluginSubmissionInterceptor, validatePluginBuiltinSubmissionAnswer } from "../../src/core/plugin-submissions.ts";
import { submissionImages } from "../../components/plugin-submission-adapters.ts";
import { buildAnswer } from "../../src/core/question-core.ts";
import { newAnswerResult } from "../../src/core/native-messages.ts";

const surfaceTarget = {};
const occurrence = { messageId:"message", contentIndex:2, toolCallId:"question", toolName:"quiz" };
const target = { sessionId:"usb-local-check-027e0122", surfaceTarget, type:"answer", channels:["answer","thinking"],
  question:{ occurrence, question:"USB 自测 · 选出正确图形", mode:"single-select", options:[{ label:"三角形",value:"tri" }] } };
const view = { ...target, available:true, revealed:true, draft:{thinking:"private"} };
const answer = { type:"answer", answer:{values:["tri"],images:[]},thinking:{text:"原思路",images:[]},readingThinking:{text:"",images:[]} };
const png = "iVBORw0KGgo=";

test("feedback follows the exact answered occurrence and only its visible reply, even with reused IDs",()=>{
  const review=startReview(project(view),target);
  const pose={id:"message",role:"assistant",content:[
    {type:"text",text:"before"},{type:"thinking",thinking:"hidden"},
    {type:"toolCall",name:"quiz",id:"question",arguments:{}},{type:"text",text:"same step"}]};
  const result={id:"result",role:"toolResult",toolName:"quiz",toolCallId:"question",details:{correct:true},
    content:[{type:"text",text:"private answer"}],isError:false};
  const first=[{...pose,id:"earlier"},result,{role:"user",id:"u",content:"private"},pose,result];
  const reply={id:"reply",role:"assistant",content:[
    {type:"thinking",thinking:"hidden"},{type:"text",text:"先化简 $3x=15$。"}]};
  const transcript=projectView([...first,reply]);
  updateReview(review,{transcript,status:"streaming",busy:true});
  const initial=feedbackPacket(review);
  assert.equal(initial.phase,"streaming");
  assert.equal(initial.text,"先化简 $3x=15$。");
  review.ack=initial.revision;
  assert.equal(feedbackPacket(review).text,undefined);
  review.ack=undefined;
  assert.equal(feedbackPacket(review).text,initial.text);
  const more={...reply,content:[...reply.content,{type:"text",text:"再得 $x=5$。"},
    {type:"toolCall",name:"quiz",id:"question",arguments:{}},{type:"text",text:"later answer"}]};
  const final=projectView([...first,more,{id:"other",role:"user",content:"unrelated"},
    {id:"other2",role:"assistant",content:[{type:"text",text:"other chat"}]}]);
  updateReview(review,{transcript:final,status:"ready"},{identity:"next"});
  const done=feedbackPacket(review);
  assert.equal(done.text,initial.text+"\n\n再得 $x=5$。");
  assert.equal(done.phase,"done");
  assert.ok(done.next);
  assert.notEqual(done.revision,initial.revision);
  updateReview(review,{transcript:final,status:"ready"},{identity:"another"});
  assert.notEqual(feedbackPacket(review).next,done.next);
});

test("a quiz verdict survives a separate demo row but an unrelated message stops the lecture",()=>{
  const quiz={type:"tool-quiz",toolCallId:"question",sourceMessageId:"message",
    sourceContentIndex:2,state:"output-available",output:{kind:"quiz",correct:false,explanation:"secret"}};
  const review=startReview(project(view),target,answer);
  const transcript=[{role:"assistant",parts:[quiz,{type:"text",text:"private question metadata"}]}];
  updateReview(review,{transcript});
  assert.equal(review.text,"**回答有误**");
  transcript.push({role:"user",parts:[{type:"data-subagent-artifact",data:{kind:"demo"}}]},
    {role:"assistant",parts:[{type:"reasoning",text:"private"},{type:"text",text:"换算单位。"}]},
    {role:"user",parts:[{type:"text",text:"private"}]},
    {role:"assistant",parts:[{type:"text",text:"unrelated answer"}]});
  updateReview(review,{transcript});
  assert.equal(review.text,"**回答有误**\n\n换算单位。");
  const artifact=transcript[1].parts[0];
  transcript[1]={role:"user",parts:[{type:"text",text:"learner"},artifact]};
  updateReview(review,{transcript});
  assert.equal(review.text,"**回答有误**");
  // The host projection includes an internal marker string before the artifact.
  transcript[1].metadata={subagentResult:{kind:"demo"}};
  updateReview(review,{transcript});
  assert.equal(review.text,"**回答有误**\n\n换算单位。");
});

test("only rendered single-document demos are offered, on request, for the current revision",()=>{
  const {document}=parseHTML(`<html><body><div data-testid="demo-card">
    <iframe data-testid="demo-iframe" title="水准测量" sandbox="allow-scripts" srcdoc="let n=1"></iframe>
    <iframe data-testid="demo-iframe" sandbox="allow-scripts allow-same-origin" srcdoc="hidden"></iframe>
    <iframe data-testid="demo-iframe" sandbox="allow-scripts" src="https://example.org" srcdoc="private"></iframe>
    <section hidden><iframe data-testid="demo-iframe" sandbox="allow-scripts" srcdoc="hidden"></iframe></section>
    </div><aside><div class="lh-paper-question"></div></aside></body></html>`);
  assert.equal(lessonDemos(document).length,1);
  const shelf=new DemoShelf(document.querySelector("aside"));
  shelf.refresh();
  const first=shelf.offer();
  assert.deepEqual(first,{id:first.id,title:"水准测量"});
  shelf.receive({needDemo:"stale"});
  assert.equal(shelf.offer().html,undefined);
  shelf.receive({needDemo:first.id});
  assert.equal(shelf.offer().html,"let n=1");
  shelf.receive({demoAck:first.id});
  assert.equal(shelf.offer().html,undefined);
  const el=document.querySelector("iframe");
  el.setAttribute("srcdoc","let n=2");
  shelf.refresh();
  assert.notEqual(shelf.offer().id,first.id);
  shelf.receive({needDemo:first.id});
  assert.equal(shelf.offer().html,undefined);
  el.remove();
  assert.equal(shelf.offer(),undefined);
  assert.deepEqual(demoPacket({...first,html:"x".repeat(320001),extra:"private"}),{...first,large:true});
  assert.deepEqual(demoPacket({...first,html:"ok",url:"file://private"}),{...first,html:"ok"});
  assert.equal(demoPacket({...first,id:"bad"}),undefined);
  const requested={...first,html:"slide"};
  const packet={figure:"large",demo:requested};
  deferDemoForFigure(packet);
  assert.deepEqual(packet,{figure:"large",demo:first});
  assert.equal(requested.html,"slide");
});

test("practice feedback starts after the new learner marker, never a previous attempt or later chat",()=>{
  const review=startReview({identity:"p"},{problem:{occurrence},messages:[{id:"old"}]});
  const attempt=id=>({role:"user",id,parts:[{type:"data-practice-thinking",data:{problemCallId:"question"}}]});
  const assistant=text=>({role:"assistant",parts:[{type:"text",text}]});
  const transcript=[attempt("old"),assistant("old reply"),attempt("posted"),assistant("this reply"),
    {role:"user",parts:[]},assistant("other chat")];
  updateReview(review,{transcript,status:"error"});
  assert.equal(review.text,"this reply");
  assert.equal(review.phase,"error");
});

function quiz(multi=false) {
  const options=["eight","three","four"].map(value=>({label:value,value}));
  const input={...view,draft:{values:["three"]},question:{...view.question,options,
    kind:"quiz",mode:multi?"multi-select":"single-select"}};
  const {document}=parseHTML(`<main data-testid="question-dock"><div data-question-options>
    ${options.map((_,i)=>`<button role="${multi?"checkbox":"radio"}" data-kbdrow="${i}" aria-checked="${i===1}"></button>`).join("")}
    </div><form><button type="submit"></button></form></main>`);
  document.querySelector("main").getClientRects=()=>[{}];
  const clicks=[];
  document.querySelectorAll("button").forEach(button=>{
    button.onclick=()=>clicks.push(button.dataset.kbdrow??"submit");
  });
  const bridge=new ChoiceBridge(),page=project(input);
  const offer=bridge.offer(document,page);
  const tap=(index,live=input)=>bridge.apply(document,project(live),live,{token:offer.token,index});
  return {bridge,document,clicks,input,offer,tap};
}

test("tablet uses displayed order, delegates to the native dock and consumes each ticket once",()=>{
  for(const multi of [false,true]){
    const {offer,input,tap,clicks}=quiz(multi);
    assert.equal(offer.multi,multi);
    assert.deepEqual(offer.selected,[1]);
    assert.match(project(input).prompt,/A\. eight\nB\. three\nC\. four/);
    assert.ok(!JSON.stringify(offer).includes("three"));
    tap(2);tap(2);tap(-1);
    assert.deepEqual(clicks,["2"]);
    const submit=quiz(multi);
    submit.tap(-1);submit.tap(-1);
    assert.deepEqual(submit.clicks,["submit"]);
  }
});

test("a panel keeps native choices alive across toolbar overflow and rejects stale docks",()=>{
  for(const multi of [false,true]) {
    const {document,bridge,input,offer,clicks}=quiz(multi);
    const root=document.querySelector("main");
    const panel=document.createElement("aside");
    root.append(panel);
    const session=new PanelSession({sessionId:input.sessionId,view:{input}},identity);
    session.attach(panel);
    const read=()=>session.read()?.view.input;
    assert.deepEqual(read().draft.values,["three"]);
    assert.equal(bridge.apply(document,project(read()),read(),{token:offer.token,index:2}),"select");
    const rows=root.querySelectorAll("[data-kbdrow]");
    rows[1].setAttribute("aria-checked",multi?"true":"false");
    rows[2].setAttribute("aria-checked","true");
    const draft=read();
    assert.deepEqual(draft.draft.values,multi?["three","four"]:["four"]);
    const ticket=bridge.offer(document,project(draft));
    assert.equal(bridge.apply(document,project(draft),draft,{token:ticket.token,index:-1}),"submit");
    assert.deepEqual(clicks,["2","submit"]);
    const late=bridge.offer(document,project(read()));
    session.remember({...input,question:{...input.question,occurrence:{...occurrence,messageId:"next"}}});
    const next=read();
    assert.notEqual(identity(next),identity(input));
    assert.equal(bridge.apply(document,project(next),next,{token:late.token,index:1}),undefined);
    root.className="invisible";
    assert.equal(project(read()),undefined);
    assert.equal(bridge.offer(document,project(next)),undefined);
    root.className="";
    session.remember({...input,sessionId:"other-session"});
    assert.equal(identity(read()),identity(next));
    panel.remove();
    assert.equal(session.read(),undefined);
  }
});

test("a scroll fold can reopen on a fresh tablet tap, a concealed teaching check cannot",()=>{
  const {document,bridge,input,offer,clicks}=quiz();
  const root=document.querySelector("main");
  const wrapper=document.createElement("section");
  const panel=document.createElement("aside");
  const form=document.createElement("div"),bar=document.createElement("button");
  root.replaceWith(wrapper);
  wrapper.append(panel,bar,form);
  form.append(root);
  form.className="invisible";
  bar.dataset.testid="question-dock-bar";
  bar.getClientRects=()=>[{}];
  bar.onclick=()=>{form.className="";clicks.push("reveal")};
  const session=new PanelSession({sessionId:input.sessionId,view:{input}},identity);
  session.attach(panel);
  const read=()=>session.read().view.input;
  const page=project(read());
  const tap={token:offer.token,index:-1};
  assert.equal(bridge.offer(document,page),offer);
  assert.ok(bridge.folded);
  assert.equal(bridge.expandForTap(document,page,{token:"stale"}),undefined);
  assert.deepEqual(clicks,[]);
  assert.equal(bridge.expandForTap(document,page,tap),true);
  assert.equal(bridge.apply(document,page,read(),tap),"submit");
  form.className="invisible";
  bar.dataset.testid="teach-check-reveal";
  assert.equal(project(read()),undefined);
  assert.equal(bridge.offer(document,page),undefined);
  assert.deepEqual(clicks,["reveal","submit"]);
});

test("ignore late taps after a switch, draft conflict, disconnect, modal or disabled submit",()=>{
  for (const invalidate of [
    f=>f.input.sessionId="next",
    f=>f.input.question.options.reverse(),
    f=>f.input.draft.values=["four"],
    f=>{ f.input.question.kind="ask"; f.input.draft.otherSelected=true; },
    f=>f.bridge.reset(),
    f=>f.document.querySelector("main").setAttribute("inert",""),
    f=>f.document.querySelector("form button").disabled=true,
    f=>f.document.querySelector("main").insertAdjacentHTML("beforeend","<dialog open></dialog>"),
    f=>f.document.querySelector("button").setAttribute("aria-checked","true")
  ]) {
    const f=quiz();
    invalidate(f);
    f.tap(-1);
    assert.deepEqual(f.clicks,[]);
  }
  const f=quiz();
  f.tap(10);
  assert.deepEqual(f.clicks,[]);
});

test("unmarked draft goes straight to the model-facing result with the chosen option and no invented method",()=>{
  const request=attach({...answer,thinking:{text:"",images:[]}},png,{draft:9,final:0,discarded:0});
  const question={...target.question,kind:"quiz",correctIndices:[1]};
  const graded=buildAnswer(question,{...request.answer,thinking:request.thinking.text},"quiz");
  const {content}=newAnswerResult("question","quiz",{...graded,images:submissionImages(request,target.channels)});
  const visible=JSON.parse(content[0].text);
  assert.equal(visible.answers[0].label,"三角形");
  assert.equal(visible.correct,true);
  assert.match(visible.thinking,/草稿 9 笔.*结合实际提交的选项或答案与草稿.*无法确定/);
  assert.equal(content.filter(block=>block.type==="image").length,1);
  assert.equal(content.at(-1).data,png);
});

test("the learner's text and answer survive alongside the labelled worksheet",()=>{
  const roles={final:3,draft:4,discarded:2};
  const result=preparePluginSubmission(attach(answer,png,roles),target);
  assert.deepEqual(result.answer,answer.answer);
  assert.match(result.thinking.text,/^原思路\n\n.*最终解法 3 笔.*草稿 4 笔.*作废 2 笔.*已放弃/);
  assert.equal(result.thinking.images.length,1);
  assert.equal(result.thinking.images[0].data,png);
  assert.equal(answer.thinking.text,"原思路");
  const previous={type:"image",mimeType:"image/png",data:png};
  const practice=attach({type:"thinking",content:{images:[previous],text:""}},png,{final:0,draft:1,discarded:4});
  assert.match(practice.content.text,/思考附图 2.*作废 4 笔.*未标记最终解法.*结合实际提交.*无法确定/);
  assert.equal(practice.content.images[0],previous);
  assert.equal(practice.content.images.length,2);
});

test("paper rows use UTF-16 boundaries after image replacement, never A./B. found in the stem",()=>{
  const input=quiz(true).input;
  const {question:q}=input;
  const src="data:image/png;base64,"+png;
  q.question="**第 $2$ 题（共 $3$ 题）**\n\n📐 求 $f'(1)$\nA. 题干列表 ![切线]("+src+")";
  q.context="B. 另一个已知条件";
  q.explanation="private rationale";
  q.options=[{value:"internal-1",label:"$2^2$\nB. 子步骤",description:"![举例]("+src+")"},
    {value:"internal-2",label:"$12$"}];
  const page=project(input);
  const body="📐 求 $f'(1)$\nA. 题干列表 〔图 1 · 切线〕\nB. 另一个已知条件";
  const start="**第 $2$ 题（共 $3$ 题）**\n\n"+body+"\n";
  const first="A. $2^2$\nB. 子步骤  〔图 2 · 举例〕\n";
  assert.equal(page.prompt,start+first+"B. $12$");
  assert.deepEqual(page.rows,[start.length,start.length+first.length]);
  assert.deepEqual(printedStem(page),{title:"第 2 题",body});
  assert.deepEqual(page.sources,[{src},{src}]);
  assert.doesNotMatch(page.prompt,/private|internal-|base64/);
  q.options[1].value=q.options[0].value;
  assert.equal(project(input).rows,undefined);
  assert.equal(project(view).rows,undefined);
  for(const prompt of ["第 2 题：求极限","第 2 题","A. 假设\nB. 已知"]) {
    assert.equal(printedStem({prompt}).body,prompt);
  }
});

test("sidebar uses the host renderer once, keeps the scroll and distinguishes receipt from submission",async()=>{
  const rendered=[];
  let disposed=0;
  const question={...target.question,kind:"quiz",question:"**第 3 题**\n\n求 $x^2$ 的导数。"};
  const input={...view,question};
  const payloads=[];
  const f=mount(async(_,m)=>{
    if(m.op==="sync")payloads.push(m);
    return {version:"v1",count:3,png};
  },input,(slot,{text})=>{
    rendered.push(text);
    slot.textContent=text;
    return {dispose(){disposed++;}};
  });
  try {
    await wait(25);
    const section=f.document.querySelector(".lh-paper-question");
    const article=section.querySelector("article");
    assert.deepEqual(rendered,["求 $x^2$ 的导数。"]);
    assert.deepEqual(payloads[0].rows,project(input).rows);
    assert.equal(section.querySelector("strong").textContent,"第 3 题");
    assert.equal(section.querySelector("span").textContent,"电脑已收稿");
    assert.match(f.document.querySelector(".lh-paper-bar").textContent,/3 笔/);
    assert.equal(f.document.querySelector(".lh-local-row").hidden,true);
    article.scrollTop=80;
    await f.submit({...target,question});
    assert.equal(section.querySelector("span").textContent,"电脑已收稿");
    f.accept();
    for(let i=0;i<25 && !section.textContent.includes("已随答案提交");i++)await wait(50);
    assert.equal(section.querySelector("span").textContent,"已随答案提交");
    assert.equal(article.scrollTop,80);
    assert.equal(rendered.length,1);
    assert.equal(disposed,0);
  } finally { f.stop(); }
  assert.equal(disposed,1);
});

test("sidebar blocks embedded images before rendering and falls back to inert text",async()=>{
  const texts=[];
  const input={...view,question:{...view.question,question:"$x$ ![参考][id]\n<img src='unknown'>",options:[]}};
  const f=mount(async()=>({version:"v",count:0}),input,(_,{text})=>{
    texts.push(text);
    throw Error("renderer unavailable");
  });
  try {
    await wait(25);
    assert.equal(texts.length,1);
    assert.doesNotMatch(texts[0],/!\[|<img/);
    const article=f.document.querySelector(".lh-paper-question article");
    assert.equal(article.textContent,input.question.question);
    assert.equal(article.querySelector("img"),null);
  } finally { f.stop(); }
});

test("the final read supplies labels even when the cached preview has a different role",async()=>{
  const f=mount(async (_,m)=>({version:m.op==="read"?"2":"1",count:1,png,
    roles:m.op==="read"?{final:0,draft:0,discarded:1}:{final:1,draft:0,discarded:0}}));
  try {
    await wait(10);
    assert.match(f.document.querySelector(".lh-ink-roles").textContent,/最终解法 1 笔/);
    assert.match((await f.submit()).thinking.text,/作废 1 笔.*全部作废/);
  } finally {f.stop();}
});

test("only inline images and the current session's snapshots are automatic",()=>{
  const hash="a".repeat(64), src="data:image/png;base64,"+png;
  const text="题图 ![ABC]("+src+") ![](/api/chats/session/images/"+hash+") "+
    "![](/api/chats/other/images/"+hash+") ![](https://example.org/a.png)";
  const {prompt,sources}=extractFigures(text,"session");
  assert.deepEqual(sources,[{src},{id:hash}]);
  assert.doesNotMatch(prompt,/base64|api\/chats|example\.org/);
  assert.match(prompt,/图 1 · ABC/);
  assert.match(prompt,/图 2/);
  assert.equal(project({...view,revealed:false,question:{...view.question,question:text}}),undefined);
  assert.deepEqual(sessionFigures({transcript:[{parts:[
    {type:"tool-show_image",output:{snapshotId:hash,path:"private"}},
    {type:"data-subagent-artifact",data:{kind:"visual",result:{svg:"<svg/>"}}},
    {type:"data-practice-thinking",data:{kind:"visual",result:{svg:"hidden"}}}
  ]}],messages:[{role:"assistant",content:[{type:"image",mimeType:"image/png",data:png}]}]}),
    [{svg:"<svg/>",id:undefined},{id:hash}]);
});

test("selected figures survive reopening, stay scoped to the question, and allow explicit removal",async()=>{
  const directory=await mkdtemp(join(tmpdir(),"pad-figure-"));
  let call;
  const start=()=>backend({dataDirectory:directory,handle(_,fn){call=fn;return ()=>{};}});
  let release=start();
  const a={op:"figure",identity:identity(view)};
  const src="data:image/png;base64,"+png;
  try {
    const {image}=await call({...a,src});
    assert.match(image.id,/^[a-f0-9]{64}$/);
    assert.equal((await call({...a,identity:"B"})).image,undefined);
    await release();
    release=start();
    assert.deepEqual((await call(a)).image,image);
    await assert.rejects(call({...a,src:"file:///test"}),/格式/);
    await assert.rejects(call({...a,src:"data:image/png;base64,"+"A".repeat(1000040)}),/大小/);
    await call({...a,src:null});
    assert.equal((await call(a)).image,null);
  } finally { await release();await rm(directory,{recursive:true,force:true}); }
});

test("only revealed learner content crosses the bridge, keyed by exact occurrence", () => {
  assert.equal(project(view).prompt,"USB 自测 · 选出正确图形\n1. 三角形");
  assert.equal(project({...view,revealed:false}),undefined);
  assert.equal(project({...view,available:false}),undefined);
  assert.equal(project({...view,channels:["answer"]}),undefined);
  assert.equal(project({type:"text"}),undefined);
  assert.notEqual(identity(target),identity({...target,sessionId:"practice2"}));
  assert.notEqual(identity(target),identity({...target,question:{occurrence:{...occurrence,contentIndex:3}}}));
});

test("native practice thoughts and custom answers retain all existing inputs", () => {
  const content = {text:"text",images:[{type:"image",mimeType:"image/png",data:png}]};
  const result = attach({type:"thinking",content},png);
  assert.equal(preparePluginSubmission(result,{type:"thinking"}).content.images.length,2);
  const custom = attach({type:"plugin-problem-submission",submission:{x:2},submissionImages:[],thinking:content},png);
  assert.deepEqual(custom.submission,{x:2});
  assert.equal(custom.thinking.images.length,2);
  assert.equal(content.images.length,1);
});

function mount(call, initial=view, mountMarkdown) {
  const {document} = parseHTML("<html><body><div></div><aside></aside></body></html>");
  const control = document.querySelector("div");
  let item, hook, close, notify, resync;
  const stop = activate({
    onResync(fn){ resync=fn; return ()=>{}; },
    onNotification(fn) { notify=fn; return ()=>{}; },
    registerTopBarItem(definition){ item=definition; return ()=>{}; },
    registerSubmissionInterceptor(definition){ hook=preparePluginSubmissionInterceptor(definition); return ()=>{}; },
    refreshSubmissions(){}, call,
    ui:{mountMarkdown, openSidePanel(where,props,options){
      assert.equal(where,surfaceTarget);
      close=props.onClose;
      const dispose=props.content(document.querySelector("aside"),options.signal);
      return {dispose};
    }}
  });
  let input=initial,transcript;
  item.mount(control,{ surfaceTarget,readContext:()=>({surface:"session",sessionId:input.sessionId,view:{input,transcript}}) });
  control.querySelector("button").click();
  let accepted=[];
  const submit = (at=target,payload=answer) => {
    accepted=[];
    return hook.intercept(payload, {...at,signal:new AbortController().signal,onAccepted(fn){accepted.push(fn);}});
  };
  const dialog=document.querySelector(".lh-ink-original");
  dialog.showModal=()=>{dialog.open=true;};
  dialog.close=()=>{dialog.open=false;dialog.onclose();};
  return { submit,pending:hook.hasPendingInput,stop,close,document,dialog,resync,ink(data){notify({topic:"ink",data});},
    change(next,history){input=next;transcript=history;},accept(){for (const callback of accepted) callback();} };
}

test("drafts and final ink enable image-only text answers, discarded work alone does not",async()=>{
  const at={...target,question:{...target.question,mode:"text",options:[],kind:"explain"}};
  const input={...answer,answer:{text:"",images:[]}};
  for(const [draft,final,discarded] of [[0,0,1],[1,0,0],[0,1,0]]) {
    const f=mount(async()=>({version:"v",count:1,png,roles:{draft,final,discarded}}),
      {...view,...at,draft:{text:""}});
    try {
      await wait(30);
      assert.equal(f.pending(at),!!(draft||final));
      const prepared=preparePluginSubmission(await f.submit(at,input),at);
      if(draft||final) {
        validatePluginBuiltinSubmissionAnswer(at.question,prepared.answer);
        assert.equal(prepared.answer.images[0].data,png);
        assert.equal(prepared.thinking.images.length,0);
        f.accept();
        assert.equal(f.pending(at),false);
      } else {
        assert.throws(()=>validatePluginBuiltinSubmissionAnswer(at.question,prepared.answer));
      }
    } finally { f.stop(); }
  }
});

test("project notes suspend question submission and resume with a new owner",async()=>{
  const sync=[];
  const n={uid:"note-test",title:"独立副本",tags:"graph",version:"cached",project:"m",count:3};
  const f=mount(async (_,m)=>{
    if(m.op==="sync") sync.push(m);
    if(m.op==="note") return {...n,prompt:"private note",png};
    if(m.op==="notes" || m.op==="library") return {projects:[{id:"m",name:"数学"}],notes:[n],pending:0};
    return {count:0,version:"1"};
  });
  try {
    await wait(30);
    const dialog=f.document.querySelector(".lh-book");
    dialog.showModal=()=>{};
    dialog.close=()=>dialog.onclose();
    const click=label=>[...f.document.querySelectorAll("button")].find(b=>b.textContent===label).click();
    click("项目笔记");
    await wait(40);
    assert.ok(dialog.textContent.includes("private note"));
    await assert.rejects(f.submit(),/关闭项目笔记/);
    click("返回做题");
    await wait(30);
    assert.ok(sync.length>=2);
    assert.notEqual(sync[0].owner,sync.at(-1).owner);
    assert.equal(sync[0].identity,sync.at(-1).identity);
    assert.ok(!JSON.stringify(sync).includes("private note"));
  } finally { f.stop(); }
});

function nextButton(doc,practice) {
  const form=doc.createElement("form");
  form.setAttribute("data-testid","composer");
  form.innerHTML='<div contenteditable="true"></div><button type="button"></button>';
  doc.body.append(form);
  const button=form.querySelector("button");
  button.setAttribute("data-testid",practice ? "next-problem-button" : "teach-check-reveal");
  button.getClientRects=()=>[{}];
  return button;
}

test("practice Next ignores busy, hidden, ambiguous and non-empty composers",()=>{
  const {document}=parseHTML("<html><body></body></html>");
  const button=nextButton(document,true);
  const review={practice:true,page:project(view),id:"practice"};
  const read=(extra={})=>nextControl(document,{input:{type:"text"},...extra},review);
  assert.equal(read().button,button);
  assert.equal(read({busy:true}),undefined);
  assert.equal(read({reconciliation:"syncing"}),undefined);
  assert.equal(read({composer:{text:"private"}}),undefined);
  button.disabled=true;
  assert.equal(read(),undefined);
  button.disabled=false;
  const form=button.closest("form");
  form.setAttribute("hidden","");
  assert.equal(read(),undefined);
  form.removeAttribute("hidden");
  const editor=form.querySelector("div");
  editor.textContent="unsent";
  assert.equal(read(),undefined);
  editor.innerHTML='<span contenteditable="false"></span>';
  assert.equal(read(),undefined);
  editor.innerHTML="";
  const images=document.createElement("ul");
  images.setAttribute("data-testid","pending-images");
  form.append(images);
  assert.equal(read(),undefined);
  images.remove();
  nextButton(document,true);
  assert.equal(read(),undefined);
});

for(const practice of [true,false]) test("tablet opens the next "+(practice?"practice problem":"hidden check")+" exactly once",async()=>{
  const at=practice ? {...target,type:"thinking",question:undefined,messages:[],
    problem:{statement:"A",occurrence:{...occurrence,toolName:"problem"}}} : target;
  const next={...view,question:{...view.question,question:"B only after reveal",occurrence:{...occurrence,messageId:"B"}}};
  const polls=[];
  let clicks=0,advance;
  const f=mount(async(_,m)=>{
    if(m.op==="sync") polls.push(m);
    return {count:0,version:"1",advance};
  },{...view,...at});
  const until=async predicate=>{
    for(let i=0;i<100 && !predicate();i++) await wait(40);
    assert.ok(predicate());
  };
  try {
    await until(()=>polls.length);
    await f.submit(at,practice ? {type:"thinking",content:{text:"test",images:[]}} : answer);
    f.accept();
    f.change(practice ? {type:"text",sessionId:target.sessionId} : {...next,revealed:false},[]);
    const button=nextButton(f.document,practice);
    button.onclick=()=>{clicks++;};
    await until(()=>polls.at(-1).feedback?.next);
    assert.equal(clicks,0);
    assert.ok(!JSON.stringify(polls).includes("B only after reveal"));
    advance=polls.at(-1).feedback.next;
    await until(()=>polls.at(-1).feedback?.phase==="advancing");
    assert.equal(polls.at(-1).feedback.next,undefined);
    assert.equal(clicks,1);
    f.change(next,[]);
    await until(()=>polls.at(-1).identity===identity(next));
    assert.equal(clicks,1);
    assert.equal(polls.at(-1).feedback,undefined);
  } finally { f.stop(); }
});

test("hold the submitted paper until a tablet tap names the current next question",async()=>{
  const later=messageId=>({...view,question:{...view.question,occurrence:{...occurrence,messageId}}});
  const b=later("b"), c=later("c");
  const history=[{role:"assistant",parts:[
    {type:"tool-quiz",sourceMessageId:"message",sourceContentIndex:2,toolCallId:"question",state:"output-available"},
    {type:"step-start",sourceMessageId:"explanation"},{type:"text",text:"only this reply"}
  ]}];
  const polls=[];
  let advance;
  const f=mount(async (_,m)=>{
    if (m.op==="sync") {
      polls.push(m);
      if (m.feedback?.next && polls.filter(p=>p.feedback?.next).length===1) {
        f.change(c,history);
        return {count:0,version:"1",advance:m.feedback.next};
      }
    }
    return {count:0,version:"1",advance};
  });
  const until=async predicate=>{
    for (let i=0;i<60 && !predicate();i++) await wait(40);
    assert.ok(predicate());
  };
  try {
    await until(()=>polls.length>0);
    await f.submit();
    f.accept();
    f.change(b,history);
    await until(()=>polls.filter(m=>m.feedback?.next).length>=2);
    const tickets=polls.filter(m=>m.feedback?.next);
    assert.equal(tickets[0].feedback.text,"only this reply");
    assert.notEqual(tickets[0].feedback.next,tickets[1].feedback.next);
    assert.ok(polls.every(m=>m.identity===identity(view)));
    await assert.rejects(f.submit(c),/上一题反馈/);
    advance=tickets[1].feedback.next;
    await until(()=>polls.at(-1).identity===identity(c));
    assert.equal(polls.at(-1).feedback,undefined);
  } finally { f.stop(); }
});

test("a faster next dock cannot skip review while the host is still acknowledging delivery",async()=>{
  const calls=[];
  const f=mount(async (_,m)=>{
    if(m.op==="sync"||m.op==="standby") calls.push(m);
    return {count:0,version:"a"};
  });
  const next={...view,question:{...view.question,occurrence:{...occurrence,messageId:"next"}}};
  try {
    await wait(50);
    await f.submit();
    f.change({type:"text",sessionId:target.sessionId},[]);
    await wait(1100);
    f.change(next,[]);
    await wait(1140);
    assert.ok(calls.length>=3);
    assert.ok(calls.every(m=>m.identity===identity(view)));
    f.accept();
    for(let n=0;n<50&&!calls.at(-1)?.feedback?.next;n++)await wait(40);
    assert.ok(calls.at(-1).feedback.next);
    assert.equal(calls.at(-1).identity,identity(view));
    assert.equal(calls.at(-1).choices,undefined);
  } finally {f.stop()}
});

test("original is a fresh PNG, becomes stale on ink, and is cleared on disconnect", async () => {
  let watch, reads=0;
  const f=mount(async (_,m)=>{
    if (m.op==="sync") watch=m.watch;
    if (m.op==="read") return {version:String(++reads),count:reads,png};
    return {version:"1",count:1,svg:"eA==",wireless:true,streaming:true};
  });
  try {
    await wait(5);
    const button=[...f.document.querySelectorAll("button")].find(b=>b.textContent==="查看提交原图");
    assert.equal(reads,0);
    await button.onclick();
    assert.ok(f.dialog.open);
    assert.equal(f.dialog.querySelector("img").src,"data:image/png;base64,"+png);
    f.ink({watch,stroke:2,points:[10,12]});
    assert.match(f.dialog.textContent,/已过期/);
    f.ink({watch,version:"2",count:2,clear:2,svg:"eA=="});
    await [...f.dialog.querySelectorAll("button")].find(b=>b.textContent==="刷新原图").onclick();
    assert.match(f.dialog.textContent,/2 笔/);
    assert.doesNotMatch(f.dialog.textContent,/已过期/);
    assert.ok(await f.submit());
    assert.equal(reads,3);
    f.ink({watch,reset:true});
    assert.equal(f.dialog.open,false);
    assert.equal(f.dialog.querySelector("img").hasAttribute("src"),false);
    assert.ok(button.disabled);
  } finally { f.stop(); }
});

test("a desktop preview refresh cannot swallow a tap already in transit",async()=>{
  const {input,document}=quiz();
  let clicked=0;
  const f=mount(async (_,message)=>{
    if (message.choices) {
      f.resync();
      return {version:"1",count:0,tap:{token:message.choices.token,index:0}};
    }
    return {version:"1",count:0};
  },input);
  try {
    const root=document.querySelector("main");
    root.querySelector("button").onclick=()=>clicked++;
    f.document.body.append(root);
    await wait(20);
    assert.equal(clicked,1);
  } finally { f.stop(); }
});

test("a desktop event refresh during PNG transfer is safe, a tablet reset is not",async()=>{
  for (const unplug of [false,true]) {
    let watch;
    const f=mount(async (_,message)=>{
      if (message.op==="sync") watch=message.watch;
      if (message.op==="read") {
        if (unplug) f.ink({watch,reset:true});
        else f.resync();
      }
      return {version:"1",count:1,png};
    });
    try {
      await wait(10);
      if (unplug) await assert.rejects(f.submit(),/切换/);
      else assert.equal((await f.submit()).thinking.images[0].data,png);
    } finally {f.stop();}
  }
});

test("changing questions during a full read rejects the old image before the next poll", async () => {
  let finish;
  const f=mount(async (_,m)=>m.op==="read" ? new Promise(resolve=>{finish=resolve;}) :
    {version:"1",count:1,png});
  try {
    await wait(5);
    const pending=f.submit();
    await wait(1);
    f.change({...view,question:{...view.question,occurrence:{...occurrence,messageId:"next"}}});
    finish({version:"1",count:1,png});
    await assert.rejects(pending,/切换/);
  } finally { f.stop(); }
});

test("an interrupted refresh cannot replace the stale image or reopen after reset", async () => {
  let watch, resolve, version="1";
  const f=mount(async (_,m)=>{
    if (m.op==="sync") watch=m.watch;
    if (m.op==="read" && version==="2") return new Promise(done=>{resolve=done;});
    return {version,count:1,png,streaming:true};
  });
  try {
    await wait(5);
    await f.document.querySelector(".lh-usb-panel > button:last-of-type").onclick();
    version="2";
    const request=f.dialog.querySelector("button").onclick();
    f.ink({watch,stroke:8,points:[3,4]});
    resolve({version,count:2,png:"eA=="});
    await request;
    assert.match(f.dialog.textContent,/已过期/);
    assert.equal(f.dialog.querySelector("img").src,"data:image/png;base64,"+png);
    const retry=f.dialog.querySelector("button").onclick();
    f.ink({watch,reset:true});
    resolve({version,count:2,png:"eA=="});
    await retry;
    assert.equal(f.dialog.open,false);
    assert.equal(f.dialog.querySelector("img").hasAttribute("src"),false);
  } finally { f.stop(); }
});

test("final pull uses latest image, fails closed offline and rejects another question", async () => {
  let offline=false;
  const f=mount(async (_,m)=>{
    if(offline) throw new Error("offline");
    if(m.op==="end") return {};
    return {version:"1",count:1,png:m.op==="read"?png:"eA=="};
  });
  try {
    await wait(5);
    assert.match(f.document.querySelector("img").src,/eA==$/);
    const changed={...target,question:{...target.question,occurrence:{...occurrence,messageId:"new"}}};
    await assert.rejects(f.submit(changed),/题目切换/);
    assert.equal(await f.submit({...target,surfaceTarget:{}}),undefined);
    offline=true;
    await assert.rejects(f.submit(),/offline/);
    offline=false;
    const prepared=preparePluginSubmission(await f.submit(),target);
    assert.deepEqual(prepared.answer,answer.answer);
    assert.equal(prepared.thinking.text,"原思路");
    assert.equal(submissionImages(prepared,target.channels).thinking[0].data,png);
    assert.ok(await f.submit());
    f.accept();
    assert.equal(await f.submit(),undefined);
    f.change({...changed,revealed:true,available:true});
    await wait(1350);
    assert.ok(await f.submit(changed));
    f.close();
    assert.equal(await f.submit(),undefined);
  } finally { f.stop(); }
});

test("USB hardware test only uses a dedicated synthetic question", {skip:process.env.PAD_USB_TEST !== "1"}, async () => {
  let handler;
  const release=backend({handle(_,fn){handler=fn;return ()=>{};}});
  const question={...view.question,question:"**USB 自测 · 选出正确图形**　$\\alpha_{AB}=226^\\circ$"};
  let lastExchange;
  const f=mount((_,data)=>(lastExchange=handler(data)), {...view,question});
  try {
    const adb=(...args)=>execFileSync(process.env.ANDROID_HOME+"/platform-tools/adb",["-d",...args],{encoding:"utf8"});
    for(let i=0;i<40 && !f.document.querySelector("strong").textContent.includes("已连接");i++) await wait(200);
    // After a wireless run the old question also contains 226. Wait for both
    // nodes in the same snapshot, including on a cold WebView start.
    let xml="";
    const heading='text="USB 自测 · 选出正确图形"';
    for(let i=0;i<8;i++){
      xml=adb("exec-out","uiautomator","dump","/dev/tty");
      if(xml.includes(heading) && xml.includes('text="226"')) break;
      await wait(400);
    }
    // The rendered heading and math are separate accessible nodes, unlike raw Markdown.
    assert.ok(xml.includes(heading));
    assert.ok(xml.includes('text="226"'));
    if (xml.includes("已存本机 · 0 笔")) {
      assert.ok(adb("shell","dumpsys window | grep mCurrentFocus").includes("local.learnharness.pad"));
      adb("shell","input stylus swipe 650 1240 1250 840 390; sleep .3; input stylus swipe 1250 840 1460 1400 390; sleep .3; input stylus swipe 1460 1400 650 1240 390");
    }
    for(let i=0;i<40 && !f.document.querySelector("img").src;i++) await wait(200);
    const prepared=preparePluginSubmission(await f.submit(),target);
    const bytes=Buffer.from(submissionImages(prepared,target.channels).thinking[0].data,"base64");
    assert.equal(bytes.subarray(0,8).toString("hex"),"89504e470d0a1a0a");
    assert.ok(bytes.length>100);
  } finally {
    f.stop();
    try { await lastExchange; } finally { await release(); }
  }
});

test("quiz confidence uses the controlled range input, invalidates old submissions and accepts 0",()=>{
  for(const multi of [true,false]){
    const f=quiz(multi),page=project(f.input),root=f.document.querySelector("main");
    const slider=f.document.createElement("input");
    slider.type="range"; slider.value="50"; slider.setAttribute("data-testid","confidence-slider");
    root.append(slider);
    const changes=[];
    slider.addEventListener("input",()=>changes.push(slider.value));
    const offer=f.bridge.offer(f.document,page);
    assert.equal(offer.confidence,50);
    assert.equal(f.bridge.apply(f.document,page,f.input,{token:offer.token,confidence:0}),"confidence");
    assert.deepEqual(changes,["0"]);
    const zero=f.bridge.offer(f.document,page);
    assert.equal(zero.confidence,0);
    slider.value="90";
    f.bridge.apply(f.document,page,f.input,{token:zero.token,index:-1});
    assert.deepEqual(f.clicks,[]);
    const now=f.bridge.offer(f.document,page);
    f.bridge.apply(f.document,page,f.input,{token:now.token,confidence:80});
    assert.deepEqual(changes,["0"]);
    slider.disabled=true;
    assert.equal(f.bridge.offer(f.document,page).confidence,undefined);
  }
});

test("native teaching instructions are registered independently of student text and removed on stop", async()=>{
  let registered,removed=false;
  const cleanup=backend({
    handle(){return ()=>{}},
    registerInstructions(spec){registered=spec;return ()=>{removed=true}}
  });
  assert.deepEqual(registered.agents,["teacher","practice","prober"]);
  assert.match(registered.text,/第一处错误/);
  assert.match(registered.text,/不例行夸奖/);
  assert.ok(!attach(answer,png,{draft:1,discarded:0,final:0}).thinking.text.includes(registered.text));
  await cleanup();
  assert.ok(removed);
});

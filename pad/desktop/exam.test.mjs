import test from "node:test";
import assert from "node:assert/strict";
import {mkdtempSync,writeFileSync,rmSync,existsSync} from "node:fs";
import {tmpdir} from "node:os";
import {join} from "node:path";
import {randomUUID} from "node:crypto";
import {ExamAI} from "./usb-handwriting/exam-ai.cjs";
import {ExamPapers} from "./usb-handwriting/exam-papers.cjs";
import {ExamSessions,keyOf} from "./usb-handwriting/exam-sessions.cjs";
import {ExamLink,page} from "./usb-handwriting/exam-link.cjs";
import {sourceInput,chunksFor,readAnalysis,overview} from "./usb-handwriting/exam-analysis.cjs";
import {priorityFor,selectReference,verifyCandidate,cardFor,calculate} from "./usb-handwriting/exam-plan.cjs";
import {mockReply,algebra,multi,teacher,math,probability,ana,sample} from "./fixtures/exam-model.cjs";

const paper="--- Page 1 ---\n"+algebra+"\n--- Page 2 ---\n"+multi;
const grant={id:randomUUID(),roots:[],own:[],unfiled:true},index={folders:[]};
const signal=new AbortController().signal;
const exam={priority:"auto",level:"match",count:2,full:true};
const input={name:"试卷.pdf",role:"paper",pdf:true,checked:true,markdown:paper};
const photo="iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+jRZkAAAAASUVORK5CYII=";
function lab(t) {
  const dir=mkdtempSync(join(tmpdir(),"lh-exam-"));
  t.after(()=>rmSync(dir,{force:true,recursive:true}));
  const calls=[];
  const model={id:"fixture",provider:"custom"};
  writeFileSync(join(dir,"settings.json"),JSON.stringify({models:{strong:{model,thinkingLevel:"medium"}}}));
  const response=r=>{
    calls.push(r);
    const {systemPrompt,messages}=r.context;
    const text=messages.at(-1).content.filter(b=>b.type==="text").map(b=>b.text).join("\n");
    return {stopReason:"stop",content:[{type:"text",text:mockReply(systemPrompt,text)}]};
  };
  const ctx={learning:{directory:dir},dataDirectory:dir,inference:{
    complete:response,catalog:()=>({models:[{...model,contextWindow:64000}]}),
    async *stream(r) {
      const message=response(r);
      const text=message.content[0].text;
      for(const delta of [text.slice(0,4),text.slice(4)])yield {type:"text_delta",delta};
      yield {type:"done",message};
    }
  }};
  const ai=new ExamAI(ctx,{}),library=new ExamPapers(ctx,ai);
  const command=(action,p={})=>library.settings({action,...p},grant);
  const create=name=>{
    const set=command("create",{name}).selected;
    command("publish",{set,enabled:true});
    return set;
  };
  const set=create("课一");
  const upload=async(data=input,course=set)=>{
    const out=command("upload",{consent:true,set:course,...data});
    await library.job?.task;
    return out;
  };
  const params=(overrides={},course=set)=>{
    const c=library.available(grant,index,"").find(c=>c.id===course);
    return {folder:"",text:"按资料命题",exam:{set:course,docs:c.docs.map(d=>d.id),revision:c.revision,...exam,...overrides}};
  };
  const docs=()=>library.resolve({...params().exam,folder:""},grant,index,true).sources;
  return {ctx,calls,ai,library,command,create,set,upload,params,docs};
}

test("page and line evidence, actual points only, skipped and unreadable pages, limits on inference",()=>{
  const [chunk]=chunksFor(sourceInput(input));
  const result=readAnalysis(chunk,{questions:[ana(math,1,4),ana(probability,2,16)],evidence:[]},"paper");
  assert.deepEqual(result.questions.map(q=>[q.facts.page,q.facts.no,q.facts.raw]),[[1,"1",algebra],[2,"2",multi]]);
  assert.deepEqual(overview(result.questions).types.composite,{n:1,marks:16,marked:1,share:80});
  assert.equal(overview(result.questions).combinations.length,1);
  const partial=readAnalysis(chunk,{questions:[{...ana(math,1,12),no:"2"},ana(probability,6,16)],evidence:[]},"teacher");
  assert.equal(partial.questions.length,1);
  assert.equal(partial.questions[0].facts.marks,null);
  assert.equal(partial.questions[0].facts.no,null);
  assert.equal(overview(partial.questions).types.single.share,undefined);
  assert.match(partial.warnings.join(" "),/第 2 页/);
  assert.throws(()=>sourceInput({...input,markdown:"扫描失败"}),/页码/);
  assert.match(sourceInput({...input,markdown:paper.replace("Page 2","Page 3")}).notices[0],/第 2 页/);
  assert.equal(readAnalysis(chunk,{questions:[{...ana(math),unreadable:true}],evidence:[]},"paper").questions.length,0);
  assert.equal(readAnalysis(chunk,{questions:[ana(math)],evidence:[]},"book").questions.length,0);
});

test("per-course import, caching after restart, revoke, replacement and removal never manufacture evidence",async t=>{
  const {ctx,ai,calls,command,library,upload,params,create,set,docs}=lab(t);
  assert.throws(()=>command("upload",{...input,set,checked:false}),/核对/);
  assert.throws(()=>command("upload",{...input,set}),/确认/);
  await upload();
  assert.equal(docs()[0].questions.length,2);
  assert.equal(calls.length,1);
  const restart=new ExamPapers(ctx,ai);
  assert.match(restart.settings({action:"upload",set,...input},grant).notice,/已复用/);
  assert.equal(calls.length,1);
  const old={...params().exam,folder:""};
  const second=create("课二");
  assert.throws(()=>library.resolve({...old,set:second},grant,index));
  assert.throws(()=>library.resolve(old,{...grant,id:"old"},index));
  assert.throws(()=>library.resolve({...old,folder:"different"},grant,index));
  await upload(input,second);
  assert.equal(calls.length,2);
  const originalFile=library.sourceFile(library.courses.find(c=>c.id===set),old.docs[0]);
  await upload({...input,replace:true,markdown:"--- Page 1 ---\n无法识别"});
  assert.ok(library.job.error);
  assert.equal(docs()[0].questions.length,2);
  await upload({...input,replace:true,markdown:"--- Page 1 ---\n"+teacher});
  assert.equal(docs()[0].questions.length,1);
  assert.equal(existsSync(originalFile),false);
  assert.throws(()=>library.resolve(old,grant,index));
  const cfg=params().exam;
  command("publish",{set,enabled:false});
  assert.ok(!library.available(grant,index,"").some(c=>c.id===set));
  command("remove",{set,doc:cfg.docs[0]});
  assert.equal(library.courses.find(c=>c.id===set).docs.length,0);
});

test("scan transcription explicitly checked, partial imports require informed choice; unsuccessful analyses retry",async t=>{
  const {ai,upload,command,set,docs,library,params}=lab(t);
  const data={image:photo,name:"scan.png",role:"teacher"};
  let n=0;
  ai.analyze=async(role,chunk)=>readAnalysis(chunk,{questions:++n===1?[]:[{...ana(math,1,8),transcription:teacher}],
    evidence:[],warnings:["另有模糊题目"]},role);
  await upload(data);
  assert.ok(library.job.error);
  await upload(data);
  assert.equal(n,2);
  const doc=params().exam.docs[0];
  assert.throws(docs);
  command("verify",{set,doc});
  assert.throws(docs);
  const result=library.resolve({...params().exam,limited:true,folder:""},grant,index);
  assert.equal(result.sources[0].questions[0].facts.source,"image");
});

test("explicit priority wins; 60/25/15 is only a fallback, weak areas return to exam-level items",async t=>{
  const {upload,docs,command,set}=lab(t);
  await upload();await upload({name:"平时练习",role:"teacher",markdown:teacher});
  assert.equal(priorityFor("以老师布置的思考题难度为主","auto"),"teacher");
  const sources=docs();
  const history=[];
  const totals={paper:0,teacher:0,style:0};
  for(let i=0;i<20;i++) {
    const ref=selectReference(sources,{history,priority:"auto"});
    totals[ref.route]++;
    history.push({outcome:"correct",meta:{...ref.item.estimate,source:ref.id,route:ref.route}});
  }
  assert.deepEqual(totals,{paper:12,teacher:5,style:3});
  command("prefer",{set,doc:sources[0].digest,preferred:true});
  assert.equal(selectReference(docs(),{priority:"teacher"}).doc.role,"teacher");
  assert.throws(()=>selectReference([sources[0]],{priority:"teacher"}));
  assert.equal(selectReference([sources[1]],{}).route,"teacher");
  const last=selectReference(sources,{text:"多维分布"});
  const record={outcome:"incorrect",meta:{...last.item.estimate,source:last.id,route:last.route},stem:"上题"};
  const retry=selectReference(sources,{history:[record,record]});
  assert.equal(retry.item.estimate.form,"composite");
  assert.deepEqual(retry.item.estimate.steps,probability.steps);
  assert.equal(cardFor(retry,sources,{history:[record]}).adjustment,"维持原卷要求");
  assert.equal(cardFor(last,sources,{history:[]}).adjustment,"维持原卷要求");
});

test("a card contains the chosen source only, scoped evidence and verifiable features; no extra call for a pass",async t=>{
  const {upload,docs,ai,calls}=lab(t);
  await upload();
  await upload({name:"考纲",role:"scope",markdown:"复习范围为导数，不需要极坐标计算。"});
  const sources=docs(),s={history:[],text:"练习复合函数求导",level:"match"};
  const q=await ai.generate(sources,s,signal);
  assert.equal(calls.length,3);
  const r=calls.at(-1);
  assert.equal(r.model.thinkingLevel,"medium");
  assert.doesNotMatch(r.context.systemPrompt,/85%|not an exam/i);
  const sent=JSON.parse(r.context.messages[0].content[0].text).card;
  assert.equal(sent.original,algebra);
  assert.ok(!JSON.stringify(sent).includes(multi));
  assert.match(sent.support[0].excerpts[0].raw,/不需要极坐标/);
  assert.equal(q.meta.page,1);assert.equal(q.meta.no,"1");assert.equal(q.meta.marks,4);
  assert.equal(q.meta.document,sources[0].digest);
  assert.equal(q.meta.question,sources[0].questions[0].key);
  const ref=selectReference(sources,s);
  const valid=sample({card:sent});
  for(const mutation of [{source:"another"},{form:"short"},{covers:[1]},{topics:["任意新考点"]},
    {difficulty:[4,1,0,1,1,0,0,1]},{solution:""},{checks:[]},{stem:"正确答案是 1"},
    {arithmetic:[{expression:"5*3",result:12,final:true}]},{correct:[0]},{options:["1","1"]}])
    assert.throws(()=>verifyCandidate({...valid,...mutation},ref,s));
  assert.equal(calculate("-(3−4)×(8÷2)"),4);
  for(const s of ["2/0","require('fs')","1 2x"])assert.throws(()=>calculate(s));
});

test("reject degraded composite, retry only one candidate, never retry network errors or a scope refusal",async t=>{
  const {upload,docs,ai}=lab(t);
  await upload();
  const s={history:[],text:"联合密度"};
  const src=docs();
  let n=0;
  ai.ask=async r=>{
    n++;
    const request=JSON.parse(r.messages[0].content[0].text);
    assert.equal(Boolean(request.repair),n===2);
    return JSON.stringify({...sample(request),stem:"什么是联合概率密度？"});
  };
  await assert.rejects(()=>ai.generate(src,s,signal),/变式未通过/);
  assert.equal(n,2);
  for(const fail of [()=>{throw Error("掉线");},()=>JSON.stringify({reject:"超出考纲"})]){
    n=0;ai.ask=async()=>{n++;return fail();};
    await assert.rejects(()=>ai.generate(src,s,signal));
    assert.equal(n,1);
  }
});

test("full paper retains marks and order, accepts only the current ink once; closed sessions reopen without billing",async t=>{
  const {upload,ai,library,params,calls}=lab(t);
  await upload();
  const sessions=new ExamSessions(library,ai);
  const s=sessions.create(params(),grant,index),run={id:s.id,token:randomUUID()};
  const classroom={run,state:grant};
  await sessions.jobs.get(s.id).task;
  const q=s.history[0];
  assert.equal(s.count,2);assert.equal(q.meta.marks,4);
  assert.ok(!q.submitted && !s.error);
  assert.equal(sessions.entries({...grant,id:"revoked"},index).length,0);
  assert.equal(sessions.side(s.id,"another"),undefined);
  assert.equal(sessions.side(s.id,s.id,"old-page"),undefined);
  assert.equal(sessions.side(s.id,s.id,q.identity).reference,undefined);
  assert.match(sessions.side(s.id,s.id,q.identity).policy,/不直接揭晓/);
  sessions.side(s.id,s.id,q.identity).markHelp();
  const atStart=page(s,q,grant,run);
  for(const field of ["correct","answer","solution","meta"])assert.equal(atStart[field],undefined);
  const key=keyOf(q),events=new Map(),sent=[];
  const input={key,count:4,version:"v4"},original={...input,png:photo};
  const link=new ExamLink(sessions,async req=>{sent.push(req);return req.op==="read"?original:input;},
    {latest:(_,id)=>events.get(id),record:(_,r)=>events.set(r.id,r.state)});
  const sync=()=>link.sync(classroom,index,grant);
  for(const action of [{index:0},{confidence:70}]) {
    input.tap={...action,token:q.token};await sync();
  }
  assert.equal(q.confidence,70);
  assert.deepEqual(q.selected,[0]);
  const submit=()=>input.tap={token:q.token,version:"v4",index:-1,count:4,attempt:randomUUID()};
  original.version="v5";submit();await sync();
  assert.equal(events.get(input.tap.attempt),"unsent");assert.equal(q.submitted,undefined);
  original.version="v4";submit();await sync();
  await sessions.jobs.get(s.id)?.task;
  await sync();
  assert.equal(events.get(input.tap.attempt),"accepted");
  assert.equal(calls.length,3);
  assert.equal(calls[2].context.messages[0].content.filter(b=>b.type==="image").length,1);
  assert.ok(!q.image);
  assert.equal(q.outcome,"incorrect");
  assert.ok(!q.feedback.text.includes("[incorrect]"));
  assert.equal(q.feedback.selected,"A");
  assert.equal(sessions.side(s.id,s.id,q.identity).reference,q.answer);
  const prior=sessions.snapshot(s.id).rows[0];
  assert.equal(prior.key,key);assert.equal(prior.answer,"A");assert.ok(prior.helped);
  input.advance=q.feedback.next;await sync();
  await sessions.jobs.get(s.id).task;
  const second=s.history.at(-1);
  assert.equal(second.meta.marks,16);
  assert.equal(second.meta.page,2);
  assert.notEqual(keyOf(second),key);
  assert.equal(sessions.side(s.id,s.id,q.identity),undefined);
  assert.ok(page(s,second,grant,run).writing);
  assert.equal(calls.length,4);
  assert.doesNotMatch(JSON.stringify(calls.at(-1)),/题目尚未提交|image\/png/);
  const restored=new ExamSessions(library,ai);
  assert.deepEqual(restored.snapshot(s.id).rows[0],prior);
  assert.equal(restored.entries(grant,index)[0].pending,true);
  assert.equal(calls.length,4);
});

test("interruptions do not auto-resend; post-exam discussion is neither a side branch nor a practice job",async t=>{
  const {upload,ai,library,params,calls}=lab(t);
  await upload();
  const first=new ExamSessions(library,ai);
  const s=first.create(params({count:1,full:false}),grant,index);
  await first.jobs.get(s.id).task;
  first.save({...s,busy:"generate",history:[]});
  const second=new ExamSessions(library,ai);
  const r=second.records.get(s.id);
  assert.equal(r.retry,"generate");
  assert.equal(second.jobs.size,0);
  assert.equal(calls.length,2);
  const q=s.history.at(-1);
  q.selected=[1];first.answer(s,q,{id:randomUUID()},{count:0});
  await first.jobs.get(s.id).task;
  assert.equal(q.outcome,"correct");
  for(const text of ["我先设 u 可以吗","还是没懂"]) {
    first.command(s,{kind:"request",text},grant,index);
    await first.jobs.get(s.id).task;
  }
  const {systemPrompt,messages}=calls.at(-1).context;
  assert.deepEqual(messages.map(m=>m.role),["user","assistant","user"]);
  assert.doesNotMatch(systemPrompt,/圈选旁支|85%/);
  assert.ok(!JSON.stringify(messages).includes("arithmetic"));
});

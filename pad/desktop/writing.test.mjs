import {test} from "node:test";
import assert from "node:assert/strict";
import {parseHTML} from "linkedom";
import {WritingBridge} from "./usb-handwriting/writing.js";
import {Notes} from "./usb-handwriting/notes.cjs";
import {randomUUID} from "node:crypto";
import {mkdtemp,rm} from "node:fs/promises";
import {tmpdir} from "node:os";
import {join} from "node:path";

function mount(practice=false) {
  const {document}=parseHTML(practice?
    '<main data-testid="practice-dock"><div data-testid="practice-thinking-field"><div contenteditable="true"></div></div><button data-testid="practice-send"></button></main>':
    '<main data-testid="question-dock"><div data-testid="answer-field"><div contenteditable="true"></div></div><form><button type="submit"></button></form></main>');
  const root=document.querySelector("main"),field=document.querySelector("[contenteditable]"),button=document.querySelector("button");
  const input=practice?{type:"thinking",draft:{thinking:""}}:{type:"answer",question:{mode:"text"},draft:{text:""}};
  let clicks=0;
  root.getClientRects=()=>[{}];
  button.onclick=()=>clicks++;
  field.addEventListener("input",()=>{input.draft[practice?"thinking":"text"]=field.textContent});
  const bridge=new WritingBridge(),page={identity:"one",prompt:"compute"};
  const offer=()=>bridge.offer(document,page,input);
  const apply=edit=>bridge.apply(document,page,input,edit,"v2");
  return {input,root,field,button,offer,apply,page,clicks:()=>clicks};
}
test("text and practice answers use the host editor and consume the submit ticket once",()=>{
  for(const practice of [true,false]) {
    const f=mount(practice);
    const text="x = 2\n<em>不是 HTML</em>";
    assert.equal(f.apply({token:f.offer().token,text}),"edit");
    assert.equal(f.field.children.length,0);
    const edit={token:f.offer().token,text,submit:true,version:"v2"};
    assert.equal(f.apply(edit),"submit");
    f.apply(edit);
    assert.equal(f.clicks(),1);
  }
});
test("late edits cannot replace another question, a concurrent edit or a file chip",()=>{
  for(const mutate of [f=>f.page.identity="two",f=>f.input.draft.text="电脑修改",
    f=>f.field.textContent="typing",f=>f.root.setAttribute("inert",""),
    f=>f.field.innerHTML='<span contenteditable="false">file</span>']) {
    const f=mount(),token=f.offer().token;
    mutate(f);
    assert.equal(f.apply({token,text:"pad"}),undefined);
    assert.notEqual(f.field.textContent,"pad");
  }
});
test("a focused editor accepts updates except while composing",()=>{
  const f=mount(), doc=f.field.ownerDocument;
  Object.defineProperty(doc,"activeElement",{value:f.field});
  const token=f.offer().token;
  f.field.dispatchEvent(new doc.defaultView.Event("compositionstart"));
  assert.equal(f.apply({token,text:"pad"}),undefined);
  f.field.dispatchEvent(new doc.defaultView.Event("compositionend"));
  assert.equal(f.apply({token:f.offer().token,text:"pad"}),"edit");
});
test("stale ink versions and disabled hosts reject submissions",()=>{
  for(const disabled of [true,false]) {
    const f=mount();
    f.button.disabled=disabled;
    f.apply({token:f.offer().token,text:"",submit:true,version:disabled?"v2":"v1"});
    assert.equal(f.clicks(),0);
  }
});
test("background notebook sync only confirms a version after persisting its complete content",async t=>{
  const dataDirectory=await mkdtemp(join(tmpdir(),"pad-confirm-"));
  t.after(()=>rm(dataDirectory,{recursive:true,force:true}));
  const book=new Notes({dataDirectory});
  const entry={uid:"note-"+randomUUID(),version:randomUUID()};
  const note={...entry,title:"test",body:"text",project:"",tags:"",favorite:false,trash:false,count:0,
    feedback:"",prompt:"",modified:123,png:""};
  const requests=[];
  const poll=()=>book.run({op:"notes",owner:randomUUID(),background:true},async req=>{
    requests.push(req);
    return {schema:2,index:[entry],note:req.pick?note:undefined};
  });
  await poll(); await poll(); await poll();
  assert.ok(requests.every(r=>r.background));
  assert.equal(requests[1].confirm,undefined);
  assert.deepEqual(requests[2].confirm,entry);
});

test("changing quiz confidence leaves unfinished text alone and cancels a stale submit",()=>{
  const f=mount();
  f.input.question.kind="quiz";
  f.root.insertAdjacentHTML("beforeend",'<input data-testid="confidence-slider" type="range" value="30">');
  const slider=f.root.querySelector("input");
  const initial=f.offer();
  assert.equal(initial.confidence,30);
  assert.equal(f.apply({token:initial.token,confidence:100}),"confidence");
  assert.equal(slider.value,"100");
  const next=f.offer();
  slider.value="50";
  f.apply({token:next.token,text:next.text,submit:true,version:"v2"});
  assert.equal(f.clicks(),0);
  assert.equal(f.field.textContent,"");
  f.input.question.kind="ask";
  assert.equal(f.offer().confidence,undefined);
});

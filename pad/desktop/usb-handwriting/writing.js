import { confidenceOffer, setConfidence } from "./choices.js";
// Use the host's own PathInput and submit control. No direct calls to grading
// or network APIs, and never replace an editor containing a path/citation chip.
const observed=new WeakSet(), composing=new WeakSet();
function current(doc,page,input) {
  if(!doc || !page || !input || doc.querySelector("dialog[open],[aria-modal=true]")) return;
  const practice=input.type==="thinking";
  if(!practice && !(input.type==="answer" && input.question.mode==="text")) return;
  const roots=[...doc.querySelectorAll(practice?'[data-testid="practice-dock"]':'[data-testid="question-dock"]')]
    .filter(el=>!el.closest('[inert],[hidden],[aria-hidden="true"]') && el.getClientRects().length);
  if(roots.length!==1) return;
  const root=roots[0];
  const field=root.querySelector(practice?'[data-testid="practice-thinking-field"] [contenteditable="true"]':'[data-testid="answer-field"] [contenteditable="true"]');
  const submit=root.querySelector(practice?'[data-testid="practice-send"]':'form button[type="submit"]');
  const text=practice?input.draft?.thinking:input.draft?.text;
  if(!field || !submit || typeof text!=="string" || text.length>16000 ||
     field.querySelector('[contenteditable=false]') || field.textContent!==text) return;
  if(!observed.has(field)) {
    observed.add(field);
    field.addEventListener("compositionstart",()=>composing.add(field));
    field.addEventListener("compositionend",()=>composing.delete(field));
  }
  if(composing.has(field)) return;
  return {root,field,submit,kind:practice?"thinking":"text",text,ready:!submit.disabled};
}

export class WritingBridge {
  reset() { this.last=undefined; }
  offer(doc,page,input) {
    const live=current(doc,page,input);
    if(!live) { this.last=undefined; return; }
    const {field,kind,text,ready}=live;
    const extra=input.question?.kind==="quiz" ? confidenceOffer(live.root) : {};
    const key=JSON.stringify([page.identity,page.prompt,kind,text,ready,extra]);
    if(this.last?.key!==key || this.last?.field!==field)
      this.last={field,key,offer:{token:crypto.randomUUID(),kind,text,ready,...extra}};
    return this.last.offer;
  }
  apply(doc,page,input,edit,version) {
    const ticket=this.last?.offer;
    if(!ticket || ticket.token!==edit?.token || this.offer(doc,page,input)!==ticket) return;
    const {root,field,submit}=current(doc,page,input);
    this.last=undefined;
    if (Object.hasOwn(edit,"confidence")) {
      if (edit.submit!==undefined || edit.text!==undefined) return;
      return setConfidence(root,ticket,edit.confidence);
    }
    if(edit.submit===true) {
      if(!ticket.ready || edit.version!==version || ticket.text!==edit.text) return;
      submit.click();
      return "submit";
    }
    if(typeof edit.text!=="string" || edit.text.length>16000) return;
    field.textContent=edit.text;
    field.dispatchEvent(new doc.defaultView.Event("input",{bubbles:true}));
    return "edit";
  }
}

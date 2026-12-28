// The host exposes a read-only question draft. Use its actual option buttons and
// form, so keyboard, mouse and tablet share the same selection and submit path.
export const confidenceStops = [0,30,50,70,90,100];

export function confidenceOffer(root) {
  const slider=root.querySelector('input[data-testid="confidence-slider"][type="range"]');
  if (!slider || slider.disabled || slider.closest('[inert],[hidden],[aria-hidden="true"]')) return {};
  const confidence=Number(slider.value);
  return confidenceStops.includes(confidence) ? {confidence} : {};
}

// Use the host's controlled range input, never rewrite a stored answer.
export function setConfidence(root,ticket,value) {
  if (!confidenceStops.includes(value) || ticket.confidence===undefined ||
      confidenceOffer(root).confidence!==ticket.confidence) return;
  const slider=root.querySelector('input[data-testid="confidence-slider"][type="range"]');
  const win=root.ownerDocument.defaultView;
  const set=Object.getOwnPropertyDescriptor(win.HTMLInputElement.prototype,"value")?.set;
  if (!set) return;
  set.call(slider,String(value));
  slider.dispatchEvent(new win.Event("input",{bubbles:true}));
  return "confidence";
}

export function choiceLayout(input) {
  const q=input.question;
  if (input.type!=="answer" || !["quiz","ask"].includes(q.kind) ||
      !["single-select","multi-select"].includes(q.mode) ||
      !q.options.length || q.options.length>26) return;
  const values=q.options.map(option=>option.value);
  if (new Set(values).size!==values.length) return;
  return {values,multi:q.mode==="multi-select",quiz:q.kind==="quiz"};
}

// A scroll collapse keeps the same revealed form, with the host's ordinary
// "Answer" bar just before it. A teach-check invitation is never such a bar.
export function foldedAnswer(root) {
  if (root.dataset.testid!=="question-dock") return;
  const bar=root.closest(".invisible")?.previousElementSibling;
  if (!bar?.matches('button[data-testid="question-dock-bar"]') || bar.disabled ||
      bar.closest('[inert],[hidden],[aria-hidden="true"],.invisible') || !bar.getClientRects().length) return;
  return bar;
}

function dock(document,layout) {
  if (!document || !layout) return;
  const docks=[...document.querySelectorAll('[data-testid="question-dock"]')]
    .filter(node=>!node.closest('[inert],[hidden],[aria-hidden="true"]') &&
      (node.closest(".invisible") ? foldedAnswer(node) : node.getClientRects().length));
  if (docks.length!==1 || document.querySelector("dialog[open],[aria-modal=true]")) return;
  const root=docks[0];
  // Free-form "Other" belongs to the desktop. Never submit an unseen value.
  if (root.querySelector('[data-testid="other-option"][aria-checked="true"]')) return;
  const {values,multi}=layout;
  const rows=[...root.querySelectorAll('[data-question-options] button[aria-checked][data-kbdrow]')];
  const submit=root.querySelector('form button[type="submit"]');
  if (!submit || rows.length!==values.length) return;
  const selected=[];
  for (const [i,row] of rows.entries()) {
    const letter=row.querySelector("[data-option-letter]")?.dataset.optionLetter;
    if (row.dataset.kbdrow!==String(i) || row.disabled || row.getAttribute("role")!==(multi?"checkbox":"radio") ||
        (letter && letter!==String.fromCharCode(65+i))) return;
    if (row.getAttribute("aria-checked")==="true") selected.push(i);
  }
  const ready=!!selected.length && !submit.disabled;
  return {root,rows,submit,offer:{size:rows.length,multi,selected,ready,...(layout.quiz ? confidenceOffer(root) : {})}};
}

// If the toolbar went away, re-read the controlled native radio/checkbox
// state. Never infer a value from the option text or a previous selection.
export function readSelection(document,layout,expectedRoot) {
  const live=dock(document,layout);
  if (!live || live.root!==expectedRoot) return;
  const dontKnow=!!live.root.querySelector('[data-question-options] button[aria-pressed="true"]');
  return {values:live.offer.selected.map(i=>layout.values[i]),dontKnow};
}

export class ChoiceBridge {
  reset() { this.last=undefined; }

  offer(document,page) {
    const current=dock(document,page?.layout);
    if (!current) return this.reset();
    const {root,offer}=current;
    const key=JSON.stringify([page.identity,page.prompt,page.layout,offer]);
    if (this.last?.root!==root || this.last.key!==key) {
      this.last={root,key,ticket:{...offer,token:crypto.randomUUID()}};
    }
    return this.last.ticket;
  }

  get folded() { return !!this.last && !!foldedAnswer(this.last.root); }

  expandForTap(document,page,tap) {
    if(!this.last || tap.token!==this.last.ticket.token) return;
    const {root,ticket}=this.last;
    const bar=foldedAnswer(root);
    if(!bar || this.offer(document,page)!==ticket) return;
    bar.click();
    return true;
  }

  // Consume before clicking. Recheck both the live draft and visible dock after
  // the network await, even when the question has the same title and options.
  apply(document,page,input,tap) {
    if (!this.last || this.last.ticket.token!==tap.token) return;
    const {ticket,root}=this.last;
    if (this.offer(document,page)!==ticket || foldedAnswer(root)) return;
    this.reset();
    if (Object.hasOwn(tap,"confidence")) {
      if (tap.index!==undefined) return;
      return setConfidence(root,ticket,tap.confidence);
    }
    const {index}=tap;
    const {values}=page.layout;
    const draft=input.draft;
    if (!Number.isInteger(index) || index < -1 || index >= ticket.size ||
        !Array.isArray(draft?.values) || draft.otherSelected || draft.values.length!==ticket.selected.length ||
        ticket.selected.some(i=>!draft.values.includes(values[i]))) return;
    const current=dock(document,page.layout);
    if (index!==-1) {
      current.rows[index].click();
      return "select";
    }
    if (!ticket.ready || draft.dontKnow || !ticket.selected.length) return;
    current.submit.click();
    return "submit";
  }
}

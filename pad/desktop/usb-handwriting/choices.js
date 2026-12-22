// The host exposes a read-only question draft. Use its actual option buttons and
// form, so keyboard, mouse and tablet share the same selection and submit path.
export function choiceLayout(input) {
  const q=input.question;
  if (input.type!=="answer" || !["quiz","ask"].includes(q.kind) ||
      !["single-select","multi-select"].includes(q.mode) ||
      !q.options.length || q.options.length>26) return;
  const values=q.options.map(option=>option.value);
  if (new Set(values).size!==values.length) return;
  return {values,multi:q.mode==="multi-select"};
}

function dock(document,layout) {
  if (!document || !layout) return;
  const docks=[...document.querySelectorAll('[data-testid="question-dock"]')]
    .filter(node=>!node.closest('[inert],[hidden],[aria-hidden="true"]') && node.getClientRects().length);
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
  return {root,rows,submit,offer:{size:rows.length,multi,selected,ready}};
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

  // Consume before clicking. Recheck both the live draft and visible dock after
  // the network await, even when the question has the same title and options.
  apply(document,page,input,tap) {
    if (!this.last || this.last.ticket.token!==tap.token) return;
    const {ticket}=this.last;
    if (this.offer(document,page)!==ticket) return;
    this.reset();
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

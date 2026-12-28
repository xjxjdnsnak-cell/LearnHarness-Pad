// The host unmounts a top-bar item when it moves to More. Its readContext
// expires then, even though the session, its dock and our panel are still live.
// Keep the native question occurrence with the panel, never the expired callback.
import { choiceLayout, foldedAnswer, readSelection } from "./choices.js";

const selector = input => input?.type==="answer" ? '[data-testid="question-dock"]' :
  input?.type==="thinking" ? '[data-testid="practice-dock"]' : "";

export class PanelSession {
  constructor(view,identity) {
    this.id=view.sessionId;
    this.identity=identity;
    this.kind=view.kind || view.view.kind;
    this.remember(view.view.input);
  }

  attach(root) {
    this.root=root;
    this.doc=root.ownerDocument;
    this.bind();
  }

  // Also called by the host's submission predicate for a newly rendered
  // question. Do no DOM work or state updates in React's render phase.
  remember(input) {
    if (!selector(input) || input.sessionId!==this.id || !this.identity(input)) return;
    if (this.native && this.identity(this.native)!==this.identity(input)) this.dock=undefined;
    this.native=input;
  }

  bind() {
    if (!this.native || !this.root?.isConnected) return;
    const roots=this.doc.querySelectorAll(selector(this.native));
    if (roots.length!==1 || (this.dock && this.dock!==roots[0])) return;
    return this.dock=roots[0];
  }

  read(control) {
    if (control) {
      const view=control.top.readContext();
      if (view?.surface!=="session" || view.sessionId!==this.id) return;
      const input=view.view.input;
      if (selector(input)) {
        this.remember(input);
        this.dock=undefined;
        this.bind();
      } else {
        this.native=this.dock=undefined;
      }
      return view;
    }
    if (!this.root?.isConnected) return;
    const view={kind:this.kind, input:{type:"text"}, transcript:[]};
    const root=this.bind();
    if (root) {
      const hidden=!!root.closest('[hidden],[aria-hidden="true"]') ||
        (!foldedAnswer(root) && (root.closest(".invisible") || !root.getClientRects().length ||
          this.doc.defaultView?.getComputedStyle?.(root).visibility==="hidden"));
      // A collapsed check may be revealed using the native Next button.
      // No prompt, options or answer leave the host before reveal.
      const input=view.input={...this.native,available:true,revealed:!hidden};
      if (!hidden) {
        const layout=choiceLayout(input);
        if (layout) input.draft=readSelection(this.doc,layout,root);
        else {
          const practice=input.type==="thinking";
          const editor=root.querySelector(practice?'[data-testid="practice-thinking-field"] [contenteditable="true"]':
            '[data-testid="answer-field"] [contenteditable="true"]');
          input.draft=editor ? {[practice?"thinking":"text"]:editor.textContent} : undefined;
        }
      }
    }
    return {surface:"session",sessionId:this.id,view,fromPanel:true};
  }
}

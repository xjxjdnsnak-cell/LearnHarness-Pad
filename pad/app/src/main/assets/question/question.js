function printMarkdown(source) {
  const math = [];
  const escape = text => text.replaceAll("&", "&amp;").replaceAll("<", "&lt;").replaceAll(">", "&gt;");

  // Tokenize before Markdown consumes LaTeX escapes and subscripts. Code spans
  // and fenced code blocks remain literal because Marked owns their boundaries.
  const delimiters = [["$$", "$$"], ["\\[", "\\]"], ["\\(", "\\)"], ["$", "$"]];
  const formula = {
    name: "formula",
    level: "inline",
    start: src => src.search(/\$|\\[([]/),
    tokenizer(src) {
      const pair = delimiters.find(([open]) => src.startsWith(open));
      if (!pair) return;
      const [open, close] = pair;
      const display = open === "$$" || open === "\\[";
      if (open === "$" && /\s/.test(src[1])) return;
      for (let i = open.length; i < src.length; i++) {
        if (!display && src[i] === "\n") return;
        if (src.startsWith(close, i)) {
          if (open === "$" && /\s/.test(src[i - 1])) return;
          const text = src.slice(open.length, i).trim();
          if (!text) return;
          return { type: "formula", raw: src.slice(0, i + close.length), text, display };
        }
        if (src[i] === "\\") i++;
      }
    },
    renderer(token) {
      math.push(token);
      return '<span data-math="' + (math.length - 1) + '"></span>';
    }
  };

  const parser = new marked.Marked({
    gfm: true, breaks: true, extensions: [formula],
    renderer: {
      html: ({ text }) => escape(text),
      image: ({ text }) => escape(text || "图片请在电脑上查看"),
      link({ tokens }) { return this.parser.parseInline(tokens); },
      checkbox: ({ checked }) => checked ? "☑ " : "☐ "
    }
  });
  const fragment = DOMPurify.sanitize(parser.parse(source), {
    RETURN_DOM_FRAGMENT: true,
    ALLOWED_TAGS: ["p","br","strong","em","del","ol","ul","li","pre","code","hr","blockquote",
      "h1","h2","h3","h4","h5","h6","table","thead","tbody","tr","td","th","span"],
    ALLOWED_ATTR: ["start","align","data-math"],
    ALLOW_DATA_ATTR: false
  });
  for (const node of fragment.querySelectorAll("[data-math]")) {
    const token = math[Number(node.dataset.math)];
    // Retain delimiters and source, never scrape the duplicate MathML and
    // HTML trees that KaTeX emits for one expression.
    node.dataset.tex = token.raw;
    node.className = token.display ? "formula display" : "formula";
    try {
      katex.render(token.text, node, {
        displayMode: token.display, throwOnError: true,
        trust: false, strict: "ignore", maxSize: 12, maxExpand: 500
      });
    } catch {
      node.textContent = token.raw;
    }
  }
  return fragment;
}

// Only this local script can make rows. Learner Markdown can't supply button
// markup, redirects, events or scripts. Every click is rechecked by the Pad.
window.renderQuestion = (source, labels=[], style="") => {
  const root=document.getElementById("question");
  root.className=style;
  root.replaceChildren(printMarkdown(source));
  if (!labels.length) return;
  const group=document.createElement("div");
  group.className="options";
  labels.forEach((label,index)=>{
    const row=document.createElement("button");
    row.type="button";
    row.disabled=true;
    const letter=document.createElement("span");
    letter.className="letter";
    letter.textContent=String.fromCharCode(65+index);
    const body=document.createElement("div");
    body.className="label";
    body.append(printMarkdown(label));
    row.append(letter,body);
    let pressed;
    row.onpointerdown=()=>{pressed=row.dataset.revision};
    row.onclick=event=>{
      if (!event.isTrusted || row.disabled || (event.detail && pressed!==row.dataset.revision)) return;
      // WebView consumes this local click; navigation and network stay blocked.
      location.href="/answer/"+row.dataset.revision+"/"+index;
    };
    group.append(row);
  });
  root.append(group);
};

window.markAnswers = (revision,multi,selected,enabled) => {
  const group=document.querySelector("#question .options");
  if (!group) return;
  group.setAttribute("role",multi?"group":"radiogroup");
  [...group.children].forEach((row,i)=>{
    row.setAttribute("role",multi?"checkbox":"radio");
    row.setAttribute("aria-checked",String(selected.includes(i)));
    row.dataset.revision=String(revision);
    row.disabled=!enabled;
  });
};

// A stylus drag makes a quote. A tap selects the entire row, including math.
window.optionAt = (x,y,revision) => {
  const w=document.documentElement.clientWidth;
  const row=document.elementFromPoint(x*w,y*w)?.closest(".options > button");
  if (!row || row.disabled || row.dataset.revision!==String(revision)) return -1;
  return [...row.parentNode.children].indexOf(row);
};

// Coordinates are relative to the WebView's width, including y. Client
// rectangles already account for vertical and horizontal scrolling.
window.quoteAt = points => {
  const scale = document.documentElement.clientWidth;
  const polygon = points.map(([x,y]) => [x*scale,y*scale]);
  const rows = new Map();
  function intervals(y) {
    if (rows.has(y)) return rows.get(y);
    const xs = [];
    let [a,b] = polygon.at(-1);
    for (const [x,h] of polygon) {
      if ((h>y)!==(b>y)) xs.push(a+(x-a)*(y-b)/(h-b));
      a=x; b=h;
    }
    xs.sort((a,b)=>a-b);
    rows.set(y,xs);
    return xs;
  }
  function hit(rect, formula=false) {
    const left=Math.max(0,rect.left), right=Math.min(scale,rect.right);
    const top=Math.max(0,rect.top), bottom=Math.min(innerHeight,rect.bottom);
    if (right<=left || bottom<=top) return false;
    const middle=(left+right)/2;
    for (let y=formula ? top+1 : (top+bottom)/2; y<bottom; y+=formula ? 2 : rect.height) {
      const xs=intervals(y);
      for (let i=0;i+1<xs.length;i+=2) {
        if (formula ? xs[i]<right && xs[i+1]>left : xs[i]<=middle && middle<=xs[i+1]) return true;
      }
    }
    return false;
  }
  const range=document.createRange();
  let result="", gap=false;
  function add(text) {
    if (gap && result) result+="\n";
    gap=false;
    result+=text;
  }
  function walk(node) {
    if (node.nodeType===Node.TEXT_NODE) {
      range.selectNodeContents(node);
      if (![...range.getClientRects()].some(r=>hit(r,true))) return;
      let offset=0;
      for (const ch of node.data) {
        range.setStart(node,offset);
        offset+=ch.length;
        range.setEnd(node,offset);
        if ([...range.getClientRects()].some(r=>hit(r))) add(ch);
        else if (result && ch.trim()) gap=true;
      }
      return;
    }
    if (node.nodeType!==Node.ELEMENT_NODE) return;
    const bounds=node.getBoundingClientRect();
    if (bounds.bottom<0 || bounds.top>innerHeight) return;
    if (node.dataset.tex) {
      const bases=node.querySelectorAll(".katex-html > .base");
      if (bases.length ? [...bases].some(base=>hit(base.getBoundingClientRect(),true)) : hit(bounds,true))
        add(node.dataset.tex);
      else gap=true;
      return;
    }
    const block=/^(P|LI|BR|PRE|H[1-6]|TH|TD|BLOCKQUOTE)$/.test(node.tagName);
    if (block) gap=true;
    for (const child of node.childNodes) walk(child);
    if (block) gap=true;
  }
  walk(document.getElementById("question"));
  return result.trim();
};

// A catalog is a projection, never a copy of a chat, tool invocation or directory.
const path = require("node:path");
const {readFileSync}=require("node:fs");
const {createHash}=require("node:crypto");

const hash=value=>createHash("sha256").update(value).digest("hex");
const validId=s=>typeof s==="string" && /^[a-z0-9][a-z0-9_-]{0,127}$/i.test(s);
const plain=(s,max=120)=>typeof s==="string" ? s.replace(/!\[[^\]]*\]\([^)]*\)/g,"〔题图〕")
  .replace(/\[(.*?)\]\((?:file|data|asset|lh):[^)]*\)/gi,"$1")
  .replace(/\b(?:file:\/\/|data:image\/)[^\s)]+/gi,"〔材料〕").trim().slice(0,max) : "";

function organization(learning) {
  let data;
  try { data=JSON.parse(readFileSync(path.join(learning.directory,"graph","source-organization.json"),"utf8")); }
  catch(e) { if (e.code==="ENOENT")return {folders:[],placements:{}}; throw e; }
  if(data.version!==1 || !Array.isArray(data.folders) || !data.placements || typeof data.placements!=="object")
    throw Error("课程目录暂不可读");
  return data;
}

// Resolve through the live tree on every authorization check. A moved or orphaned
// source must not fall back to an unfiled grant.
function catalog(org,sessions,grant) {
  const byId=new Map(org.folders.filter(f=>validId(f.id)).map(f=>[f.id,f]));
  const paths=new Map();
  for(const f of byId.values()) {
    const seen=new Set(),labels=[];
    let row=f;
    while(row && !seen.has(row.id)) {
      seen.add(row.id);
      labels.unshift(plain(row.name,80));
      if(row.parentId===null) {
        if(grant.roots.includes(row.id)) paths.set(f.id,{id:f.id,name:labels.join(" / ").slice(0,240),
          root:row.id,ancestors:[...seen]});
        break;
      }
      row=byId.get(row.parentId);
    }
  }
  const owned=new Set(grant.own);
  const entries=[];
  for(const s of sessions) {
    if(!validId(s.id) || !["teach","practice"].includes(s.kind))continue;
    const placement=Object.hasOwn(org.placements,s.id) ? org.placements[s.id] : null;
    if(placement && placement.folderId!==null && !validId(placement.folderId))continue;
    const folder=placement?.folderId || "";
    if(folder ? !paths.has(folder) : !grant.unfiled && !owned.has(s.id))continue;
    // The record's version is its file format (currently 2), not a revision.
    // Reject stale controls even when a turn reuses the same tool ID.
    const version=Number.parseInt(hash(JSON.stringify([s.id,s.updatedAt,s.messageCount,
      s.pendingQuestion,s.pendingProblem,folder,s.phase])).slice(0,12),16);
    const ended=grant.ended?.[s.id]===version;
    entries.push({id:s.id,title:plain(placement?.name || s.title) || "未命名课程",
      folder,root:paths.get(folder)?.root || "",rootName:paths.get(paths.get(folder)?.root)?.name || "",
      kind:s.kind,at:Date.parse(s.updatedAt)||0,version,
      busy:!!(s.busy || s.compacting),pending:!!(s.pendingQuestion || s.pendingProblem),ended});
  }
  return {folders:[...paths.values()],entries:entries.sort((a,b)=>b.at-a.at),
    otherBusy:sessions.some(s=>s.busy || s.compacting)};
}

function browse(index,want={}) {
  const words=plain(want.query,80).toLocaleLowerCase().split(/\s+/);
  const names=new Map(index.folders.map(f=>[f.id,f]));
  const rows=index.entries.filter(s=> {
    if(want.pending && (s.ended || !s.pending))return false;
    const folder=names.get(s.folder);
    if(want.folder!=null && want.folder!==s.folder && !folder?.ancestors.includes(want.folder))return false;
    const text=(s.title+" "+(folder?.name || "未分类")).toLocaleLowerCase();
    return words.every(w=>text.includes(w));
  });
  const offset=Number.isSafeInteger(want.offset) && want.offset>=0?want.offset:0;
  return {total:rows.length,offset,items:rows.slice(offset,offset+24),tag:Number.isInteger(want.tag)?want.tag:0};
}

// The native map is an append-only ledger. A later line can relate a
// seemingly harmless name to another subject or a private file. Check ALL
// provenance, not just the first definition. Do not read imported files.
function projectTopics(learning,index,folder) {
  if (!folder || typeof learning.readGraphFile!=="function" ||
      !index.folders.some(f=>f.id===folder))return [];
  const folders=new Set(index.folders.filter(f=>f.ancestors.includes(folder)).map(f=>f.id));
  const allowed=new Set(index.entries.filter(e=>folders.has(e.folder)).map(e=>e.id));
  if(!allowed.size)return [];
  const byId=new Map();
  for(const line of learning.readGraphFile("nodes.jsonl")) {
    if(!validId(line.id))continue;
    const {id,name,statement,provenance}=line;
    if(!Array.isArray(provenance) || !provenance.length ||
       !provenance.every(p=>allowed.has(p?.chatId))) {
      byId.set(id,null);
      continue;
    }
    if(byId.has(id))continue;
    const pick=typeof name==="string" && typeof statement==="string" &&
      name.trim() && name.length<=180 && statement.trim() && statement.length<=6000 &&
      plain(name,180)===name && plain(statement,6000)===statement ? {id,name,statement} : null;
    byId.set(id,pick);
  }
  return [...byId.values()].filter(Boolean).map(pick=>({pick,
    key:hash(JSON.stringify([folder,pick.id,pick.name,pick.statement]))}));
}

function occurrenceKey(session,part,kind) {
  const name=part.type.slice(5);
  if(!part.sourceMessageId || !Number.isInteger(part.sourceContentIndex) || !part.toolCallId)return "";
  return hash(JSON.stringify([session,kind,part.sourceMessageId,part.sourceContentIndex,part.toolCallId,name]));
}

// optionOrder maps a displayed letter to an *authored* position. Some
// desktop versions also persist options/answer.index in display order.
// Never shuffle again or apply that permutation to the already shuffled list.
function answerText(output,labels) {
  if(output?.dontKnow)return "我不知道";
  const answers=output?.answers;
  if(!Array.isArray(answers))return plain(output?.text,1500);
  return answers.map(a=>{
    const matches=labels.filter(([,o])=>o?.label===a.label &&
      (a.value==null || o.value==null || o.value===a.value));
    const letter=matches.length===1 ? matches[0][0] : "";
    return [letter,plain(a.label || a.text,1400)].filter(Boolean).join(" · ");
  }).filter(Boolean).join("、").slice(0,1800);
}

// Only public, completed question occurrences may enter the review browser.
// A dangling tool can contain a solution and even the next unrevealed question.
function lessonRecord(id,messages,reviewBody,source=[]) {
  // The native practice view leaves a posed problem "input-available"
  // even after the student has answered. It also omits the content index.
  // Resolve the exact step + tool occurrence, never pair by title or by a
  // tool ID alone. Only the original index crosses this boundary.
  const poses=new Map();
  for(const message of source) {
    if(message.role!=="assistant" || !Array.isArray(message.content))continue;
    for(const [n,block] of message.content.entries()) {
      if(block.type!=="toolCall" || block.name!=="problem")continue;
      const name=JSON.stringify([message.id,block.id]);
      poses.set(name,poses.has(name)?null:n);
    }
  }
  const rows=[];
  let last="";
  for(const [idx,m] of messages.entries()) {
    if(m.role!=="assistant")continue;
    let text=[],step;
    for(let part of m.parts) {
      if(part.type==="step-start")step=part.sourceMessageId;
      if(part.type==="step-start" && text.length){last=text.join("\n\n").slice(-24000);text=[];}
      if(part.type==="text" && part.text?.trim())text.push(plain(part.text,16000));
      const practice=part.type==="tool-problem";
      if(!practice && !["tool-probe","tool-quiz","tool-ask_user_question","tool-recall"].includes(part.type))continue;
      if(practice && !part.sourceMessageId)part={...part,sourceMessageId:step,
        sourceContentIndex:poses.get(JSON.stringify([step,part.toolCallId]))};
      const key=occurrenceKey(id,part,practice?"thinking":"answer");
      if(!key || part.state!=="output-available" && !(practice && part.state==="input-available"))continue;
      const o=part.output || {};
      let detail;
      if(practice) {
        for(let i=idx+1;i<messages.length;i++){
          const candidate=messages[i];
          if(candidate.role==="assistant" && candidate.parts.some(p=>p.type==="tool-problem"))break;
          detail=candidate.parts.find(p=>p.type==="data-practice-thinking" && p.data?.problemCallId===part.toolCallId)?.data;
          if(detail)break;
        }
        if(!detail)continue;
      } else if(!o.kind || !o.answeredAt && !o.answers && !o.dontKnow && !o.text)continue;
      const q=part.input||{};
      const prompt=plain(practice?q.statement:o.questionText || q.question,12000);
      if(!prompt)continue;
      const options=Array.isArray(q.options)?q.options:[];
      const order=Object.entries(o.optionOrder||{}).filter(([k,n])=>/^[A-Z]$/.test(k) && Number.isInteger(n))
        .map(([label,n])=>[label,options[n-1]]).filter(([,item])=>typeof item?.label==="string");
      const labels=order.length ? order.map(([label,item])=>label+". "+plain(item.label,800)) :
        (Array.isArray(o.options)?o.options:[]).slice(0,26).map(opt=>"· "+plain(opt.label,800));
      const occurrence={messageId:part.sourceMessageId,contentIndex:part.sourceContentIndex,
        toolCallId:part.toolCallId,toolName:part.type.slice(5)};
      const feedback=reviewBody({transcript:messages},{occurrence,practice,before:new Set(messages.slice(0,idx+1).map(m=>m.id))});
      const answer=practice?plain(detail?.text || detail?.content?.text,1800)
        .replace(/(?:^|\n+)【平板自动说明 · 思考附图 \d+】[^\n]*$/u,""):answerText(o,order);
      rows.push({key,prompt:[prompt,...labels].join("\n").slice(0,16000),answer,
        feedback:plain(feedback,48000),confidence:[0,30,50,70,90,100].includes(o.confidence)?o.confidence:undefined});
    }
    if(text.length)last=text.join("\n\n").slice(-24000);
  }
  return {rows,last};
}

module.exports={organization,catalog,browse,lessonRecord,projectTopics,hash,validId,plain};

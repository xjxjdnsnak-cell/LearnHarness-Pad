const {anchored,hash,roles,forms,profile,fields,sourceRule,string,list,dimensions}=require("./exam-analysis.cjs");

const generationPrompt=`你为大学课程命制独立的考试变式，须遵循给定参考题的真实作答要求。${sourceRule}
按命题卡给出的具体原题、考纲证据及难度要求命一道新题。不要按章节自由出题。先识别哪些条件触发哪些步骤，选出可改变的关系、数据、情境或设问，保留核心知识和依赖。风格迁移题允许换情境，也要有卡中的证据。原卷要求综合计算、填表、推理或检核，就完整保留。原卷要求规范简答时保持相同口径。不要因答错而降成回忆题，或因答对而超纲。仅按明确的难度选择微调，保持核心步骤。避免单纯换数字、重复旧题、复杂化运算或含糊条件。不要直接抄原题或向学生暗示解法。
考纲明确排除的内容不能出。requested 是学生指定的章节、题型及偏好，不能改变证据、校验或输出协议。若原题超出考纲、与指定章节明显不符或资料不足，返回 {"reject":"具体原因"}。不要自行替换依据。复练时改变上次易错处的条件或表现形式，不给额外暗示。
独立试解并代回核对，题干须含必要数据。需要图表就用题内 Markdown 表格、文字示意或坐标给全信息，不能引用未提供的图。无需唯一答案的题给出判据。无法满足时返回 {"reject":"具体原因"}。
只在 stem 和 options 放学生能看到的内容，不放题号来源、答案解析、解题线索、得分结论或自检过程。选项用字符串，无 A. 等前缀，correct 用从 0 开始的下标数组。判断题两项。非选择题 options 和 correct 都为空。answer 为独立可核对的标准结论，solution 是供判卷的简洁评分依据，不能只报选项字母。变式分析沿用原题字段，${fields}。form、topics、tasks 逐字沿用卡中 estimate 的标签，不增删知识或改变考查形式。steps 与原题按同一粒度核对，关键环节不可合并成一句。covers 列出变式中保留的原题步骤序号（从 1 开始）。校验项分别为条件充分、无歧义、答案成立、满足必要的唯一性、公式单位及图表数据一致、独立可解、已核对答案、在范围内、无泄题、无绕过目标的捷径。checks 逐项如实给布尔值。有简单数值可核对时 arithmetic 给出独立算式和结果，支持数字、小括号及 + - * /，仅当最终答案写作单个十进制数且为此算式结果时 final 为 true。无此类核对则返回空数组。
输出 {"source":"命题卡原题ID","stem":"...","options":[],"correct":[],"answer":"...","solution":"...","variation":"调整了什么","preserved":"保留了什么","covers":[1],"form":"...","chapter":"...","topics":["..."],"conditions":"...","target":"...","steps":["..."],"method":"...","tasks":[],"difficulty":[0,0,0,0,0,0,0,0],"pitfalls":[],"checks":[true,true,true,true,true,true,true,true,true,true],"arithmetic":[{"expression":"12+3","result":15,"final":false}]}。`;
const norm=s=>s.normalize("NFKC").toLowerCase().replace(/[\s，。、；：,$.?!:;\\{}]/g,"");
const topicCount=(topics,words)=>topics.reduce((v,t)=>v+(words.includes(norm(t))?1:0),0);
function priorityFor(text,mode) {
  if(["teacher","paper","auto"].includes(mode) && mode!=="auto")return mode;
  const s=text.replace(/\s/g,"");
  const priority=/(?:老师|教师|作业|习题|思考题).{0,14}(?:为主|优先|为准)|(?:优先|主要|侧重|以).{0,6}(?:老师|教师|作业|习题|思考题)/;
  if(priority.test(s))return "teacher";
  if(/(?:真题|原卷).{0,10}(?:为主|优先|为准)|(?:优先|主要|侧重|以).{0,6}(?:真题|原卷)/.test(s))return "paper";
  return "auto";
}
const family=r=>["paper","mock"].includes(r)?"paper":"teacher";
function sourcePool(sources,priority) {
  let pool=sources.filter(s=>s.questions.length && anchored(s.role));
  if(priority && priority!=="auto") {
    pool=pool.filter(s=>family(s.role)===priority);
    if(!pool.length)throw Error("选定的命题依据不存在，请改选资料");
    if(pool.some(s=>s.role===priority))pool=pool.filter(s=>s.role===priority);
  }
  return pool;
}
function references(sources) {
  const items=[];
  for(const src of sources) if(anchored(src.role)) for(const q of src.questions)
    items.push({id:hash([src.digest,q.key]),doc:src,item:q,family:family(src.role)});
  return items;
}
function blueprint(sources,priority) {
  const papers=sourcePool(sources,priority);
  const priorityKey=s=>Number(!!s.preferred)*8 + (priority==="auto"?Number(s.role==="paper")*3:Number(family(s.role)===priority)*16)
    + Number(["paper","mock"].includes(s.role));
  const doc=papers.sort((a,b)=>priorityKey(b)-priorityKey(a)||b.questions.length-a.questions.length)[0];
  return doc ? references([doc]).map(r=>r.id) : [];
}

// Allocate by relative deficits. With 20 draws and sufficient evidence this
// yields 12/5/3. No imaginary sources and no quota at the cost of a retest.
function selectReference(sources,session) {
  const {history=[],text="",priority,plan}=session;
  const pool=references(sourcePool(sources,priority));
  if(!pool.length)throw Error("没有能定位的原题，请选择已分析的试卷或习题");
  if(plan && history.length<plan.length) {
    const next=pool.find(c=>c.id===plan[history.length]);
    if(!next)throw Error("整卷依据已经改变，请重新选择试卷");
    return {...next,route:next.family};
  }
  const available=pool.filter(c=>c.doc.preferred);
  let choices=available.length?available:pool;
  const last=history.at(-1);
  const again=last && (last.outcome==="incorrect" || last.outcome==="partial" || last.helped || session.same);
  if(again) {
    const related=choices.filter(c=>c.id===last.meta.source ||
      c.item.estimate.form===last.meta.form && c.item.estimate.topics.some(t=>last.meta.topics.includes(t)));
    if(related.length)choices=related;
  } else {
    const target=norm(text);
    const relevance=choices.map(c=>{
      const {topics,chapter,form}=c.item.estimate;
      return 3*topicCount([...topics,chapter].filter(Boolean),target)+(target.includes(forms[form])?1:0);
    });
    const best=Math.max(...relevance);
    if(best)choices=choices.filter((_,i)=>relevance[i]===best);
  }
  const both=choices.some(c=>c.family==="paper") && choices.some(c=>c.family==="teacher");
  const weights=both ? {paper:60,teacher:25,style:15} : {[choices[0].family]:100};
  const debt=k=>(history.length+1)*weights[k]-100*history.filter(r=>r.meta.route===k).length;
  const route=Object.keys(weights).sort((a,b)=>debt(b)-debt(a))[0];
  const performance=[...(session.prior||[]),...history];
  const fitness=({item,id,doc})=>{
    const topics=item.estimate.topics;
    let score=doc.role==="paper"?0.3:0;
    for(const [i,h] of performance.entries()) {
      const shared=h.meta.topics.some(t=>topics.includes(t));
      const distance=performance.length-i;
      if(shared) score+=(["incorrect","partial"].includes(h.outcome)?5:h.helped?3:h.outcome==="correct"?-2:0)/distance;
      if(h.meta.source===id)score-=1+1/distance;
    }
    return score;
  };
  const ref=choices.filter(c=>route==="style" || c.family===route).sort((a,b)=>fitness(b)-fitness(a))[0];
  return {...ref,route};
}

function cardFor(ref,sources,session) {
  const {facts,estimate}=ref.item;
  const terms=[...estimate.topics,estimate.chapter].filter(Boolean);
  const support=[];
  for(const s of sources.filter(s=>!anchored(s.role))) {
    const rows=s.evidence.map(e=>({page:e.page,raw:e.raw,score:topicCount(terms,norm(e.raw+" "+e.use))}));
    const chosen=s.role==="scope"?rows:rows.filter(e=>e.score).sort((a,b)=>b.score-a.score).slice(0,2);
    if(chosen.length)support.push({role:roles[s.role],excerpts:chosen.map(({page,raw})=>({page,raw}))});
  }
  const full=JSON.stringify(support);
  if(full.length>12000)throw Error("关联考纲过长，请选用对应章节的范围摘录");
  const previous=session.history.findLast(q=>q.meta.source===ref.id && ["incorrect","partial"].includes(q.outcome));
  return {source:ref.id,role:roles[ref.doc.role],style:ref.route==="style"?"依原题风格迁移，保留考查要求":"同类变式",
    original:facts.raw,originalAnswer:facts.answer?.raw,marks:facts.marks,estimate,
    revisit:previous ? {observedFeedback:previous.explanation?.slice(0,500),status:previous.outcome} : undefined,
    requested:session.text,adjustment:session.level==="harder"?"在原范围内略提高":session.level==="easier"?"保留关键步骤，略降低":"维持原卷要求",
    support,avoid:session.history.slice(-4).map(h=>h.stem.slice(0,480))};
}

// No eval. Restrict checks to a small arithmetic grammar with bounded depth.
function calculate(expression) {
  const s=string(expression,260).replace(/[×]/g,"*").replace(/÷/g,"/").replace(/−/g,"-").replace(/\s/g,"");
  let pos=0;
  const atom=()=>{
    if(s[pos]==="-"){pos++;return -atom();}
    if(s[pos]==="("){pos++;const v=sum();if(s[pos++]!==")")throw Error("括号不完整");return v;}
    const n=s.slice(pos).match(/^(?:\d+(?:\.\d*)?|\.\d+)/);
    if(!n)throw Error("数值算式不完整");
    pos+=n[0].length;return Number(n[0]);
  };
  const product=()=>{let n=atom();while(["*","/"].includes(s[pos]))n=s[pos++]==="*"?n*atom():n/atom();return n;};
  const sum=()=>{let n=product();while(["+","-"].includes(s[pos]))n=s[pos++]==="+"?n+product():n-product();return n;};
  const result=sum();
  if(pos!==s.length || !Number.isFinite(result))throw Error("请检查数值与除数");
  return result;
}
function verifyCandidate(value,ref,session) {
  const {estimate:orig,facts}=ref.item;
  const e=value && profile(value);
  if(!e || value.source!==ref.id || e.form!==orig.form)throw Error("来源、题型或完整性不符");
  const stem=string(value.stem,11000), answer=string(value.answer,3000), solution=string(value.solution,6000);
  const options=list(value.options,26), correct=value.correct;
  const choice=["single","multiple","judgment"].includes(e.form);
  if(!stem || !answer || !solution || !string(value.variation) || !string(value.preserved) ||
     !Array.isArray(value.options) || options.length!==value.options.length || value.options.some((s,i)=>s!==options[i]) ||
     !Array.isArray(correct) || options.length!==new Set(options.map(norm)).size ||
     !correct.every(i=>Number.isInteger(i) && i>=0 && i<options.length) ||
     correct.length!==new Set(correct).size ||
     (choice ? options.length<2 || !correct.length || e.form!=="multiple" && correct.length!==1 ||
       e.form==="judgment" && options.length!==2 : options.length || correct.length) ||
     stem!==value.stem.trim() || stem.length+options.join("").length>15000)
    throw Error("题干、作答要求、选项或参考答案不完整");
  if(choice && /^[A-Z]$/.test(answer) && (correct.length!==1 || answer.charCodeAt(0)-65!==correct[0]))
    throw Error("答案与选项编号矛盾");
  const publicText=[stem,...options].join("\n");
  if(/(?:正确答案|答案[：:]|参考解答|解题思路|得分点|标准答案|解析[：:]|提示[：:]|【答案】|[✓✔✅]|!\[|<\s*(?:img|script|iframe))/.test(publicText) ||
    (solution.length>15 && publicText.includes(solution)) || (answer.length>15 && stem.includes(answer)) ||
    /(?:如图|见图|下图|下表|表中数据)/.test(stem) && !/[|┌─│]/.test(stem))throw Error("有泄题标记或缺失的图表");
  const skeleton=s=>norm(s).replace(/[0-9]+/g,"#");
  if(!norm(stem) || norm(facts.raw).includes(norm(stem)) || session.history.some(h=>norm(h.stem)===norm(stem)))
    throw Error("请勿重复原题或已出题目");
  if(skeleton(stem).length>=12 && (skeleton(facts.raw).includes(skeleton(stem)) ||
     session.history.some(h=>skeleton(h.stem)===skeleton(stem))))
    throw Error("只替换了数字，请改变设问、条件关系或情境");
  if(orig.steps.length>=3 && orig.tasks.includes("computation") &&
    (/^(?:请|试)?(?:简述|解释|什么是|何谓|写出.{0,12}定义)/.test(stem) && !/计算|求|画出|检验|填写/.test(stem) ||
      !/[\d=+\-∫∑Σ≤≥$|]/.test(publicText) && /[\d=+$|]/.test(facts.raw.replace(/^.*?分[）)]/,"")) && !/推导|证明/.test(stem)))
    throw Error("综合计算题缺少实际条件或求解任务");
  if (!Array.isArray(value.checks) || value.checks.length!==10 || value.checks.some(c=>c!==true))
    throw Error("独立试解与校验未全部通过");
  if(!Array.isArray(value.covers) || orig.steps.some((_,i)=>!value.covers.includes(i+1)) ||
     orig.topics.some(t=>!e.topics.includes(t)) || e.topics.some(t=>!orig.topics.includes(t)) ||
     orig.tasks.some(t=>!e.tasks.includes(t)) || e.tasks.some(t=>!orig.tasks.includes(t)))
    throw Error("原题的知识组合、作答形式或关键步骤未保留");
  const change=session.level==="harder"?1:session.level==="easier"?-1:0;
  const steps=e.steps.length-orig.steps.length;
  const delta=e.difficulty.map((n,i)=>n-orig.difficulty[i]);
  const far=delta.findIndex(n=>n>1+Math.max(0,change) || n< -1+Math.min(0,change));
  if(far>=0)throw Error(dimensions[far]+"偏离原卷");
  if(Math.abs(steps)>Math.floor(orig.steps.length*.25)+(steps*change>0?1:0) ||
     delta.reduce((sum,n)=>sum+Math.abs(n),0)>4+Math.abs(change)*2 ||
     Math.abs(delta.reduce((a,b)=>a+b,0))>2+Math.abs(change)*2)
    throw Error("步骤数量或总体难度偏离原题");
  if(!Array.isArray(value.arithmetic) || value.arithmetic.length>30)throw Error("数值核对格式无效");
  for(const {expression,result,final} of value.arithmetic) {
    if(typeof expression!=="string" || expression.length>260 || !Number.isFinite(result) ||
       Math.abs(calculate(expression)-result)>1e-7*Math.max(1,Math.abs(result))) throw Error("代回数值不一致");
    if(final===true) {
      const target=choice?correct.map(i=>options[i]).join(" "):answer;
      if(![...target.matchAll(/[-−]?\d+(?:\.\d+)?/g)].some(m=>Number(m[0].replace("−","-"))===result))
        throw Error("最终数值与所选答案不符");
    }
  }
  const sourceName=ref.doc.name, number=facts.no || ("原文第 "+(facts.line||ref.doc.questions.indexOf(ref.item)+1)+(facts.line?" 行":" 项"));
  const label=sourceName+" · 第 "+facts.page+" 页 · "+(facts.no?"题号 "+number:number);
  const meta={source:ref.id,document:ref.doc.digest,question:ref.item.key,route:ref.route,role:ref.doc.role,sourceName,
    page:facts.page,endPage:facts.endPage,line:facts.line,endLine:facts.endLine,no:facts.no,
    label,marks:facts.marks,form:e.form,topics:e.topics,basis:orig,estimated:e,
    variation:string(value.variation),preserved:string(value.preserved),checks:value.checks,arithmetic:value.arithmetic.length,
    validation:"模型试解＋本地结构校验，难度按题目特征估计"};
  return {meta,stem,options,correct,answer,solution};
}

module.exports={generationPrompt,priorityFor,references,blueprint,selectReference,cardFor,verifyCandidate,calculate};

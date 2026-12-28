// Synthetic, deterministic protocol fixtures. Not samples of model quality.
const algebra="1.（4 分）已知 f(x)=(2x+1)²，求 f′(1)。 A.6 B.12 C.3 D.9";
const multi="2.（16 分）某二维随机变量在 0<x<y<1 上的密度为 kx，其余为 0。求归一化常数、两个边缘密度，判断独立性并求 P(X<Y/2)。";
const teacher="1.（8 分）求曲线 y=(x+1)² 在 (2,9) 处的切线斜率。 A.3 B.6 C.9 D.12";
const math={form:"single",chapter:"导数",topics:["复合函数求导"],conditions:"给定函数与点",target:"导数值",
  steps:["内外层求导","代入自变量"],method:"链式法则",tasks:["computation","choice"],
  difficulty:[1,1,0,1,1,0,0,1],pitfalls:["漏乘内层导数"]};
const probability={form:"composite",chapter:"多维分布",topics:["联合密度","边缘分布","独立性","事件概率"],
  conditions:"给出联合密度及区域",target:"求常数、边缘、独立性、事件概率",
  steps:["识别区域","归一化","求两个边缘密度","判断独立","在子区域积分"],
  method:"分区二重积分",pitfalls:["积分上下限"],tasks:["computation","choice"],
  difficulty:[3,2,2,3,3,0,1,2]};
const ana=(data,start=1,marks=null)=>({...data,start,end:start,no:String(start),marks,unreadable:false,notes:""});
const sample=({card:c})=>{
  const calc=c.estimate.form==="composite";
  const n=c.avoid.length+2;
  const stem=calc?"设密度 $f(x,y)=cy$ 的非零区域为 $0<y<x<2$。确定 $c$、各边缘密度和独立性，再求 $P(Y<X/2)$。":
    "曲线 $y=("+n+"x+1)^2$ 在横坐标为 1 的点处，切线斜率是多少？";
  const a=2*n*(n+1);
  return {...c.estimate,stem,source:c.source,checks:Array(10).fill(true),covers:c.estimate.steps.map((_,i)=>i+1),
    variation:"改变所求情境和参数",preserved:c.estimate.method,
    options:calc?[]:[String(a/2),String(a),"1","-2"],correct:calc?[]:[1],
    answer:calc?"c=3/4，非独立，概率 1/4":String(a),
    solution:calc?"归一化后 c=3/4。边缘密度分别为 3x²/8、3y(2−y)/4（0 至 2），不独立，子三角形积分为四分之一。":
      "外导乘内导，2·"+(n+1)+"·"+n+"="+a,
    arithmetic:calc?[]:[{expression:"2*"+(n+1)+"*"+n,result:a,final:true}]};
};
function mockReply(system,body) {
  if(system.includes("逐题建立考试档案")) {
    const qs=[];
    if(body.includes("复习范围"))return JSON.stringify({questions:[],warnings:[],evidence:[{start:1,end:1,use:"限导数"}]});
    if(body.includes("f(x)"))qs.push(ana(math,1,4));
    if(body.includes("切线斜率"))qs.push(ana(math,1,8));
    if(body.includes("二维随机变量"))qs.push(ana(probability,qs.length+1,16));
    return JSON.stringify({questions:qs,evidence:[],warnings:[]});
  }
  if(system.includes("命制独立的考试变式"))return JSON.stringify(sample(JSON.parse(body)));
  if(system.includes("判定标识")){
    if(body.includes("非零区域"))return "[partial]\n先把区域画出来。固定 $x$ 时，$y$ 从 0 走到 $x$。";
    return (body.includes("incorrect")?"[incorrect]":"[correct]")+"\n先对外层平方求导，再乘括号里的一次项系数。";
  }
  return "把括号里的量换成 $u$，再看 $u$ 随 $x$ 的变化。";
}
module.exports={mockReply,algebra,multi,teacher,math,probability,ana,sample};

package local.learnharness.pad

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import org.json.JSONObject
import org.json.JSONArray

private val shade=Color(0xfff2f5fa)
private val blue=PaperStyle.navy
private val edge=RoundedCornerShape(9.dp)

private fun courseTime(millis:Long):String {
    if(millis<=0)return ""
    val date=Instant.ofEpochMilli(millis).atZone(ZoneId.systemDefault())
    val today=LocalDate.now()
    val pattern=when {
        date.toLocalDate()==today->"今天 HH:mm"
        date.year==today.year->"M 月 d 日 HH:mm"
        else->"yyyy 年 M 月 d 日"
    }
    return date.format(DateTimeFormatter.ofPattern(pattern))
}

@Composable
private fun StudyAction(label:String,enabled:Boolean=true,secondary:Boolean=false,action:()->Unit) {
    val modifier=Modifier.fillMaxWidth().heightIn(min=52.dp)
    val content: @Composable RowScope.()->Unit={ Text(label,fontSize=16.sp,fontWeight=FontWeight.SemiBold) }
    if(secondary)OutlinedButton(onClick=action,enabled=enabled,shape=edge,modifier=modifier,content=content)
    else Button(onClick=action,enabled=enabled,shape=edge,modifier=modifier,content=content)
}

@Composable
private fun Caption(label:String) {
    Text(label,fontSize=14.sp,color=PaperStyle.muted,lineHeight=21.sp)
}

@Composable
private fun Heading(label:String) {
    Text(label,fontSize=17.sp,color=PaperStyle.ink,fontWeight=FontWeight.SemiBold)
}

private fun RemoteStudy.close(b:InkBoard) {
    page=null
    b.desk.welcome=false
}

private val InkBoard.canLeaveLesson get()=canRequestSubmit && saveLabel=="已存本机" &&
    !link.handIns.waiting && !link.recall.busy && !reviewing && correction==null

// A restarted host cannot return to the pending question until the very
// same course is opened again. No transition to another paper is implied.
private fun InkBoard.mayOpen(row:JSONObject)=canLeaveLesson ||
    (link.handIns.waiting && !link.connected && canRequestSubmit && saveLabel=="已存本机" &&
        !reviewing && correction==null && link.study.verifying==row.optString("id"))

@Composable
internal fun LearningHub(b:InkBoard) {
    val s=b.link.study
    if(b.draft!=null || b.libraryOpen || b.correction!=null)return
    if(s.offer.isNotEmpty()) {
        AlertDialog(onDismissRequest=s::decline,title={Text("允许独立学习？")},
            text={Text(s.offer)},dismissButton={TextButton(onClick=s::decline){Text("保留原权限")}},
            confirmButton={Button(onClick={s.allow();s.page=CoursePage.ACCESS}){Text("允许并核对编号")}})
        return
    }
    val page=s.page ?: return
    fun back() {
        when {
            page==CoursePage.RECORD && s.item.isNotEmpty()->s.item=""
            page==CoursePage.RECORD->s.show(CoursePage.LIBRARY)
            page==CoursePage.HOME->s.close(b)
            else->s.show()
        }
    }
    Dialog(onDismissRequest=::back,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(shape=RoundedCornerShape(14.dp),color=PaperStyle.pageWhite,
            modifier=Modifier.padding(horizontal=14.dp,vertical=18.dp).widthIn(max=630.dp).fillMaxWidth()
                .heightIn(max=820.dp).imePadding()) {
            Column(Modifier.padding(horizontal=24.dp,vertical=14.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
                    if(page!=CoursePage.HOME)TextButton(onClick=::back) {Text("‹ 返回")}
                    val title=when(page) {
                        CoursePage.HOME->"今天学什么"
                        CoursePage.LIBRARY->"课程与历史"
                        CoursePage.START->"新建学习任务"
                        CoursePage.LIVE->"本课 · 继续学习"
                        CoursePage.ACCESS->"独立学习权限"
                        CoursePage.RECORD->if(s.item.isEmpty())"本课记录" else "历史原稿 · 只读"
                    }
                    Text(title,Modifier.weight(1f),fontSize=21.sp,fontWeight=FontWeight.Bold,color=blue)
                    TextButton(onClick={s.close(b)}) {Text(if(b.link.prompt.isEmpty())"回到画布" else "返回本题")}
                }
                Row(Modifier.fillMaxWidth().background(shade,edge).padding(horizontal=14.dp,vertical=10.dp),
                    verticalAlignment=Alignment.CenterVertically) {
                    if(s.busy || s.current?.optBoolean("busy")==true) {
                        CircularProgressIndicator(Modifier.size(16.dp),strokeWidth=2.dp)
                        Spacer(Modifier.width(10.dp))
                    }
                    Text(s.status,Modifier.weight(1f),color=blue,fontSize=14.sp)
                    if(page!=CoursePage.ACCESS)Text("权限",Modifier.clickable { s.show(CoursePage.ACCESS) }
                        .padding(horizontal=8.dp,vertical=6.dp),color=blue)
                }
                if(s.notice.isNotEmpty() && s.notice!=s.status)Caption(s.notice)
                val checked=s.recovered
                val lookup=s.verifying
                if(lookup!=null && s.online && (page==CoursePage.HOME || page==CoursePage.LIVE)) {
                    TextButton(onClick={
                        s.history(lookup)
                        if(checked!=null)s.item=checked.getString("key")
                    }) {
                        Text(if(checked==null)"上次提交待确认 · 核对本课记录" else
                            "上次已提交 ${checked.getInt("count")} 笔 · 查看作答和讲解")
                    }
                }
                if(!s.online && s.trusted && !s.notice.startsWith("请在电脑核对"))
                    Caption("电脑需要保持唤醒、运行 LearnHarness 并启用插件。打开应用后会自动重连。仍可在本机写草稿和笔记。")
                key(page,s.item) {
                    Column(Modifier.weight(1f,fill=false).verticalScroll(rememberScrollState()),
                        verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        when(page) {
                            CoursePage.HOME->StudyStart(b,s)
                            CoursePage.LIBRARY->CourseLibrary(b,s)
                            CoursePage.START->NewCourse(b,s)
                            CoursePage.LIVE->CurrentCourse(b,s)
                            CoursePage.RECORD->CourseRecord(b,s)
                            CoursePage.ACCESS->StudyPermission(b,s)
                        }
                        Spacer(Modifier.height(3.dp))
                    }
                }
            }
        }
    }
}

@Composable
private fun StudyPermission(b:InkBoard,s:RemoteStudy) {
    if(s.trusted) {
        Heading("电脑 "+s.station+"     平板 "+s.code)
        Text("授权范围由电脑指定。本机可新建课程、浏览授权项目和续学，发起学习或主课提问会使用电脑的教学模型。")
        Caption("撤销后已存笔迹仍在，原有配对和项目笔记的同步权限不变。")
        if(s.online)StudyAction("进入学习"){s.show()}
        TextButton(onClick={s.revoke()}){Text("撤销独立学习权限",color=MaterialTheme.colorScheme.error)}
    } else {
        Heading("只需在电脑设置一次")
        Text("1. 完成配对和教学模型配置。\n2. 打开电脑「设置 → 平板手写」，选定课程范围并发起授权。\n3. 在两端核对编号后，电脑保持唤醒并停在首页。")
        Caption("仅局域网模式需在同一网络。外出学习请提前确认跨网已配对，电脑休眠或退出程序后无法开始。")
    }
    TextButton(onClick={s.close(b);b.desk.help=true}) {Text("查看原有连接与配对")}
}

@Composable
private fun StudyStart(b:InkBoard,s:RemoteStudy) {
    val next=s.recent
    if(next!=null) {
        Caption("最近学习")
        Heading(noteLabel(next.optString("title")))
        val project=next.optString("rootName").ifBlank { "未分类" }
        val stage=if(next.optBoolean("pending"))"待作答" else "可续学"
        Caption("$project  ·  $stage")
    }
    val can=b.canLeaveLesson && !s.busy
    if(!b.canLeaveLesson)Caption("请先返回当前题、抬笔并等本机保存或交卷结果。")
    if(next!=null)StudyAction("继续学习",b.mayOpen(next) && s.mayResume) {
        if(b.link.connected && next===s.current) {
            if(b.link.prompt.isNotEmpty())s.close(b) else s.show(CoursePage.LIVE)
        } else s.send("resume",next)
    }
    if(next==null)Caption("从一句话开始，或从以前的课程继续。")
    StudyAction("新建学习任务",can,secondary=next!=null && s.mayResume) {s.show(CoursePage.START)}
    OutlinedButton(onClick={s.show(CoursePage.LIBRARY)},shape=edge,modifier=Modifier.fillMaxWidth().height(50.dp)) {
        Text(if(next==null)"继续学习 · 课程与历史" else "切换课程 · 查看历史",fontSize=16.sp)
    }
    if(s.current!=null) {
        TextButton(onClick={s.show(CoursePage.LIVE)}){Text("给主课提要求、暂停或结束本次练习")}
    }
    HorizontalDivider(color=PaperStyle.rule)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly) {
        TextButton(onClick={s.close(b)}){Text(if(b.link.prompt.isEmpty())"自由书写" else "返回本题")}
        TextButton(onClick={s.close(b);b.libraryOpen=true}){Text("项目笔记")}
        TextButton(onClick={s.close(b);b.desk.help=true}){Text("连接电脑")}
    }
    if(b.desk.drafts.isNotEmpty())Caption("有 ${b.desk.drafts.size} 份笔记草稿可恢复")
    var skip by remember { mutableStateOf(b.desk.prefs.getBoolean("skip",false)) }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Checkbox(skip,{skip=it;b.desk.prefs.edit().putBoolean("skip",it).apply()})
        Caption("下次直接进入画布")
    }
}

@Composable
private fun FolderField(s:RemoteStudy,filter:Boolean) {
    var open by remember { mutableStateOf(false) }
    val entries=s.data.entriesOf("folders")
    val selected=if(filter)s.folder else s.target
    val title=when(selected) {
        null->"全部项目"
        ""->if(filter)"未分类" else "不放入文件夹"
        else->entries.find { it.getString("id")==selected }?.getString("name") ?: "请重新选择项目"
    }
    fun pick(id:String?) {
        if(filter) {s.folder=id;s.offset=0} else if(s.target!=id){
            s.pickPoint();s.target=id.orEmpty()
            if(s.mode=="exam")s.mode="teach"
        }
        open=false
    }
    Box {
        OutlinedButton(onClick={open=true},modifier=Modifier.fillMaxWidth().heightIn(min=48.dp),shape=edge) {
            Text(title,Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis)
            Text("⌄")
        }
        DropdownMenu(expanded=open,onDismissRequest={open=false}) {
            if(filter)DropdownMenuItem(text={Text("全部项目")},onClick={pick(null)})
            DropdownMenuItem(text={Text(if(filter)"未分类" else "不放入文件夹")},onClick={pick("")})
            entries.forEach {f-> DropdownMenuItem(text={Text(f.getString("name"))},onClick={pick(f.getString("id"))}) }
        }
    }
    if(s.data.optBoolean("moreFolders"))Caption("目录过长，只显示前 650 个文件夹。仍可搜索课程。")
}

@Composable
private fun PointPicker(s:RemoteStudy) {
    if(s.target.isBlank())return
    val pick=s.point?.takeIf { it.folder==s.target }
    if(pick!=null) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text("已选 · "+pick.name,Modifier.weight(1f),color=blue)
            TextButton(onClick={s.pickPoint()}){ Text("移除") }
        }
    } else {
        TextButton(onClick={s.browsingPoints=!s.browsingPoints}) {
            Text(if(s.browsingPoints)"收起知识点" else "从项目知识图谱选一个知识点")
        }
    }
    if(!s.browsingPoints)return
    OutlinedTextField(s.pointFilter,{s.pointFilter=it.take(60);s.pointStart=0},shape=edge,
        modifier=Modifier.fillMaxWidth(),label={Text("搜索本项目的知识点")},singleLine=true)
    val data=s.data.optJSONObject("topics")?.takeIf { it.optString("folder")==s.target }
    when {
        data?.optBoolean("unavailable")==true -> Caption("图谱暂时不可用，仍可直接输入学习要求。")
        data==null || data.optString("filter")!=s.pointFilter.trim().lowercase() || data.optInt("offset")!=s.pointStart ->
            Caption(if(s.online)"正在读取知识点…" else "请等待电脑重新连接。")
        data.optInt("total")==0 -> Caption("暂无匹配的知识点。这里只列出来源全部属于所选目录的课程内容，也可以直接输入章节。")
        else -> {
            for(item in data.entriesOf("items")){
                val point=StudyPoint(s.target,item.getString("key"),item.getString("name"))
                Text(point.name,Modifier.fillMaxWidth().clickable {s.pickPoint(point)}.padding(vertical=12.dp),color=blue)
            }
            Pager(data,12){s.pointStart=it}
        }
    }
}

@Composable
private fun NewCourse(b:InkBoard,s:RemoteStudy) {
    FolderField(s,false)
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp),verticalAlignment=Alignment.CenterVertically) {
        FilterChip(s.mode=="teach",{s.mode="teach"},{Text("教学")})
        FilterChip(s.mode=="practice",{s.mode="practice"},{Text("专项练习")})
        FilterChip(s.mode=="exam",{s.pickPoint();s.mode="exam"},{Text("考试")})
    }
    if(s.mode=="exam") { ExamStart(b,s);return }
    PointPicker(s)
    OutlinedTextField(s.topic,{s.topic=it.take(4000)},modifier=Modifier.fillMaxWidth(),minLines=2,maxLines=5,
        label={Text("知识点、章节或完整的学习要求")},placeholder={Text("例如，明天考高数，帮我复习复合函数求导。")},shape=edge)
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        listOf("复合函数求导","微积分第一章","匀速运动").forEach { example ->
            AssistChip({s.topic=example},{Text(example)})
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Caption("题量")
        listOf(0,1,3,5,10).forEach { n ->
            FilterChip(s.count==n,{s.count=n},{Text(if(n==0)"自定" else "$n 题")})
        }
    }
    val point=s.point?.takeIf { it.folder==s.target }
    val sentence=s.topic.trim().ifEmpty {point?.let {"复习「${it.name}」"}.orEmpty()}
    val custom=sentence.contains(Regex("([0123456789一二两三四五六七八九十几]+\\s*(道|题)|只讲|不出题)"))
    val suffix=if(s.count==0 || custom)"" else "\n请安排 ${s.count} 道题，一次一题，等我答完再讲。"
    Caption(if(suffix.isBlank())"按上面的原文发送。" else "会附加要求 · "+suffix.trim())
    val allowed=s.target.isEmpty() || s.data.entriesOf("folders").any { it.optString("id")==s.target }
    StudyAction("开始学习",s.ready && sentence.isNotEmpty() && b.canLeaveLesson && allowed) {
        s.send("create",text=sentence+suffix)
    }
    Caption("使用电脑的教学模型和原生学习记录，可能消耗额度。题量由模型按要求安排。")
}

@Composable
private fun ExamStart(b:InkBoard,s:RemoteStudy) {
    val packet=s.data.optJSONObject("papers")?.takeIf { it.optString("folder")==s.target }
    if(packet==null) {
        Caption("正在核对资料。若始终没有结果，请确认电脑插件为 0.24 或以上。")
        return
    }
    val sets=packet.entriesOf("sets")
    if(sets.isEmpty()) {
        Caption("本项目没有可用的考试资料。请在电脑「设置 → 平板手写 → 考试资料」导入原题，打开本平板的使用权限，再选相同项目。")
        return
    }
    var picked by remember(s.target) { mutableStateOf("") }
    val set=sets.firstOrNull{it.optString("id")==picked}?:sets.first()
    val revision=set.getString("revision")
    Heading("选择考试资料")
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        for(item in sets)FilterChip(item===set,{picked=item.getString("id")},{Text(item.getString("name"))})
    }
    key(revision) {
        val docs=set.entriesOf("docs")
        var selected by remember { mutableStateOf(docs.filter{it.optBoolean("ready")}.map{it.getString("id")}.toSet()) }
        var confirmed by remember { mutableStateOf(false) }
        var priority by remember { mutableStateOf("auto") }
        var level by remember { mutableStateOf("match") }
        var count by remember { mutableIntStateOf(3) }
        var goal by remember { mutableStateOf("") }
        if(docs.isEmpty())Caption("尚未分析试卷或习题。请在电脑添加资料。")
        val names=mapOf("paper" to "真题","mock" to "模拟卷","teacher" to "教师题","homework" to "课后习题",
            "scope" to "考纲","book" to "教材")
        for(doc in docs) {
            val id=doc.getString("id")
            val ready=doc.optBoolean("ready")
            val checked=id in selected
            val status=when {
                !ready -> "请在电脑核对识别结果"
                doc.optBoolean("issues") -> "部分可用"
                doc.optBoolean("preferred") -> "已分析 · 主要依据"
                else -> "已分析"
            }
            Row(Modifier.fillMaxWidth().clickable(enabled=ready) {
                selected=if(checked)selected-id else selected+id
                confirmed=false
            }.padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically) {
                Checkbox(checked,null,enabled=ready,modifier=Modifier.padding(end=10.dp))
                Column(Modifier.weight(1f)) {
                    Text(doc.getString("name"),fontWeight=FontWeight.Medium)
                    Caption(names[doc.optString("role")].orEmpty()+" · "+status)
                    if(checked && doc.optString("summary").isNotBlank())Caption(doc.optString("summary"))
                }
            }
        }
        val using=docs.filter { it.getString("id") in selected }
        val refs=using.sumOf { it.optInt("n") }
        val partial=using.any {it.optBoolean("issues")}
        if(refs==0)Caption("需要至少一道可核对的原题。考纲和教材只用来限定范围与核对答案。")
        else Caption("共 ${refs} 道可定位原题。只统计所选资料，难度按题目特征估计。")
        if(partial)Row(Modifier.clickable{confirmed=!confirmed},verticalAlignment=Alignment.CenterVertically) {
            Checkbox(confirmed,{confirmed=it})
            Text("有内容未读清，同意只用已核实的部分")
        }
        HorizontalDivider(color=PaperStyle.rule)
        Caption("命题依据")
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            for((p,label) in listOf("auto" to "按资料设置","teacher" to "教师题为主","paper" to "试卷为主"))
                FilterChip(priority==p,{priority=p},{Text(label)})
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            for((p,label) in listOf("match" to "原题难度","easier" to "略降低","harder" to "略提高"))
                FilterChip(level==p,{level=p},{Text(label)})
        }
        Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
            for(n in listOf(1,3,5,10,0))FilterChip(count==n,{count=n},{Text(if(n==0)"依卷顺序" else "$n 题")})
        }
        if(count==0)Caption("选一份主要试卷，依照可用原题的顺序、题型与已知分值逐题出变式。")
        OutlinedTextField(goal,{goal=it.take(1200)},modifier=Modifier.fillMaxWidth(),label={Text("章节或特别要求（可选）")},
            placeholder={Text("例如，先练第二章的综合计算题")},shape=edge,maxLines=4)
        val suitable=when(priority) {
            "paper" -> using.any {it.optString("role") in listOf("paper","mock") && it.optInt("n")>0}
            "teacher" -> using.any {it.optString("role") in listOf("teacher","homework") && it.optInt("n")>0}
            else -> true
        }
        if(!suitable)Caption("所选资料中没有这类题，请更换命题依据。")
        StudyAction("开始考试练习",s.ready && b.canLeaveLesson && refs>0 && suitable && (!partial || confirmed)) {
            val exam=JSONObject().put("set",set.getString("id")).put("revision",revision)
                .put("docs",JSONArray(selected.toList())).put("priority",priority).put("level",level)
                .put("count",if(count==0)1 else count).put("full",count==0).put("limited",confirmed)
            s.send("create",text=goal.trim().ifBlank{"按所选资料命题"},exam=exam)
        }
        Caption("每次出一题。使用电脑当前教学模型，检查不通过时最多重制一次。记录保存在本机插件，可从课程历史续练。")
    }
}

@Composable
private fun CourseLibrary(b:InkBoard,s:RemoteStudy) {
    OutlinedTextField(s.search,{s.search=it.take(80);s.offset=0},label={Text("搜索项目、子文件夹或课程")},singleLine=true,
        shape=edge,modifier=Modifier.fillMaxWidth(),trailingIcon={
            if(s.search.isNotEmpty())TextButton(onClick={s.search="";s.offset=0}) {Text("清空")}
        })
    FolderField(s,true)
    val list=s.data.optJSONObject("list")?.takeIf { it.optInt("tag")==s.queryTag }
    val folders=s.data.entriesOf("folders")
    val query=s.search.trim()
    if(query.isNotEmpty()) {
        val words=query.split(Regex("\\s+"))
        val matched=folders.filter { f->words.all { word->f.getString("name").contains(word,ignoreCase=true) } }
        if(matched.isNotEmpty()) {
            Caption("在匹配的项目中新建")
            Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                for(f in matched.take(12))AssistChip({s.pickPoint();s.target=f.getString("id");s.show(CoursePage.START)},
                    { Text("＋ "+f.getString("name")) })
            }
        }
    }
    Row(verticalAlignment=Alignment.CenterVertically) {
        Heading("最近学习")
        Spacer(Modifier.weight(1f))
        FilterChip(s.unfinished,{s.unfinished=!s.unfinished;s.offset=0},{Text("只看未答题")})
    }
    if(list==null)Caption(if(s.online)"正在读取课程…" else "请等待电脑连接")
    else {
        if(list.optInt("total")==0)Caption("没有符合条件的课程，请检查搜索范围或新建任务。")
        for(row in list.entriesOf("items")) {
            Row(Modifier.fillMaxWidth().clickable {s.history(row.getString("id"))}.padding(vertical=8.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(noteLabel(row.optString("title")),maxLines=2,overflow=TextOverflow.Ellipsis,
                        fontSize=16.sp,fontWeight=FontWeight.Medium)
                    val folder=folders.find {it.getString("id")==row.optString("folder")}
                        ?.optString("name") ?: row.optString("rootName").ifBlank { "未分类" }
                    val stage=when {
                        row.optBoolean("busy")->"生成中"
                        row.optBoolean("ended")->"已结束"
                        row.optBoolean("pending")->"待作答"
                        else->"可续学"
                    }
                    val time=remember(row.optLong("at")) {courseTime(row.optLong("at"))}
                    Caption(listOf(folder,stage,time,"查看记录").filter(String::isNotBlank).joinToString("  ·  "))
                }
                TextButton(onClick={s.send("resume",row)},enabled=s.mayResume && b.mayOpen(row)){Text("进入")}
            }
            HorizontalDivider(color=PaperStyle.rule)
        }
        Pager(list,24) {s.offset=it}
    }
    TextButton(onClick={s.folder?.let {s.pickPoint();s.target=it};s.show(CoursePage.START)}) {Text("＋ 新建学习任务")}
}

@Composable
private fun Pager(data:JSONObject,step:Int,pick:(Int)->Unit) {
    val offset=data.optInt("offset")
    val total=data.optInt("total")
    if(total>step || offset!=0)Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
        TextButton(onClick={pick((offset-step).coerceAtLeast(0))},enabled=offset>0){Text("上一页")}
        TextButton(onClick={pick(offset+step)},enabled=offset+step<total){Text("下一页")}
    }
}

@Composable
private fun CurrentCourse(b:InkBoard,s:RemoteStudy) {
    val row=s.current
    if(row==null) {
        val last=s.previousCourse
        if(last.isNotBlank()) {
            Caption("本课联动已暂停。可先查看记录，确认进度后再续学。")
            StudyAction("查看刚才的课程记录",s.online){s.history(last)}
        } else Caption("暂时没有打开的课程。")
        StudyAction("查看最近学习",secondary=last.isNotBlank()){s.show(CoursePage.LIBRARY)}
        return
    }
    Heading(row.optString("title"))
    val exam=row.optJSONObject("exam")
    if(exam!=null) {
        Caption("考试 · ${exam.optInt("n")}/${exam.optInt("total")}    依据  "+exam.optString("material"))
        if(exam.optString("source").isNotBlank())Caption("本题来源  "+exam.optString("source"))
        if(exam.optBoolean("canRetry"))StudyAction("重新请求未完成的部分",s.ready && b.canLeaveLesson){s.send("retry")}
        if(exam.optBoolean("done") && !row.optBoolean("busy"))Caption("本组已完成，可查看记录或继续练同类题。")
    }
    val text=s.data.optString("text")
    if(s.data.optBoolean("readFailed"))Caption("暂时无法读取讲解，请稍后查看本课记录。")
    else if(text.isNotBlank())QuestionMarkdown(text,220)
    else Caption(if(row.optBoolean("busy"))"等待首段讲解…" else if(row.optBoolean("pending"))"题目正在同步到画布" else "可发送新的学习要求。")
    if(b.link.connected && b.link.prompt.isNotEmpty())StudyAction("回到题目与草稿"){s.close(b)}
    Caption("主课要求会记入本课。只想问某一步，请回到题目用「圈选追问」。")
    OutlinedTextField(s.instruction,{s.instruction=it.take(4000)},modifier=Modifier.fillMaxWidth(),
        enabled=!s.waiting,maxLines=4,label={Text("向主课提出新的要求")},shape=edge)
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
        for(q in listOf("换个讲法","再来一道同类题")) AssistChip({s.instruction=q},{Text(q)},enabled=!s.waiting)
        Button(onClick={s.send("request",text=s.instruction)},shape=edge,
            enabled=s.ready && s.instruction.isNotBlank() && b.canLeaveLesson) {Text("发送到主课")}
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        TextButton(onClick={s.history(row.getString("id"))}){Text("本课记录")}
        TextButton(onClick={s.show(CoursePage.LIBRARY)}){Text("切换课程")}
        val enabled=b.canLeaveLesson && s.online && !s.busy && !row.optBoolean("busy")
        TextButton(onClick={s.send("pause")},enabled=enabled){Text("暂停学习")}
        TextButton(onClick={s.send("end")},enabled=enabled){Text("结束本次")}
    }
    Caption("暂停和结束都会保留电脑上的原会话、作答和本机草稿。")
}

@Composable
private fun CourseRecord(b:InkBoard,s:RemoteStudy) {
    val data=s.data.optJSONObject("record")
    val row=data?.optJSONObject("entry")
    if(data==null || row==null || row.optString("id")!=s.course) {
        Caption(if(s.data.optBoolean("missing"))"未找到课程，可能已移出授权范围。" else "正在读取本课记录…")
        return
    }
    Heading(row.optString("title"))
    if(s.item.isEmpty()) {
        StudyAction("进入本课",s.mayResume && b.mayOpen(row)){s.send("resume",row)}
        Caption("已作答 · 最新在前")
        if(data.optInt("total")==0)Caption("尚无可回看的已答题记录。")
        for(q in data.entriesOf("items")) {
            Row(Modifier.fillMaxWidth().clickable {s.item=q.getString("key")}.padding(vertical=12.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Text(noteLabel(q.optString("title").lineSequence().take(2).joinToString(" ")),
                    Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis)
                Text("回看 ›",color=blue)
            }
            HorizontalDivider(color=PaperStyle.rule)
        }
        Pager(data,16){s.historyStart=it}
        if(data.optString("last").isNotEmpty()) {
            Caption("最近讲解")
            QuestionMarkdown(data.optString("last"),190)
        }
        return
    }
    val q=data.optJSONObject("picked")
    val id=s.item
    if(q?.optString("key")!=id) {
        Caption(if(data.optBoolean("itemMissing"))"暂时找不到这道题，请返回刷新记录。" else "正在核对原题与本机草稿…")
        return
    }
    val prompt=q.getString("prompt")
    if(q.optString("reference").isNotBlank())Caption("本题来源  "+q.optString("reference"))
    if(q.optBoolean("helped"))Caption("交卷前看过提示，建议再独立练一道同类题。")
    val answer=q.getString("answer")
    val feedback=q.getString("feedback")
    // The whole record already scrolls. Let a display formula and four
    // answer rows occupy the same reading surface instead of clipping at A.
    QuestionMarkdown(prompt,480)
    val level=if(q.has("confidence"))"    把握度 ${q.getInt("confidence")}%" else ""
    var original by remember(id) { mutableStateOf<OriginalPage?>(null) }
    var failed by remember(id) { mutableStateOf(false) }
    LaunchedEffect(id) {
        s.reviewed(id)
        b.readCoursePaper(id,prompt,answer,feedback,b.notebook.studyProject(row)) {snapshot->
            original=snapshot;failed=snapshot==null
        }
    }
    val sheet=original
    val own=when {
        answer.isNotBlank()->noteLabel(answer)
        sheet!=null && sheet.draft.ink.isNotEmpty()->"本机手写稿 · ${sheet.draft.ink.size} 笔"
        sheet!=null || failed->"未记录文字答案"
        else->"核对中…"
    }
    Text("我的答案 · "+own+level,color=blue,fontWeight=FontWeight.Medium)
    when {
        failed ->Caption("本机草稿暂时无法读取，原文件保留。")
        sheet==null ->Caption("正在读取原稿…")
        sheet.draft.ink.isEmpty() ->Caption("本机没有找到这题的手写笔迹。")
        else->Box(Modifier.fillMaxWidth().height(206.dp).border(1.dp,PaperStyle.rule,edge)) {
            OriginalPaper(sheet,b.gesturesLocked,fit=true)
        }
    }
    Caption("本题讲解")
    if(feedback.isEmpty())Caption("没有找到这道题的可见讲解。") else QuestionMarkdown(feedback,480)
    val turns=sheet?.draft?.turns.orEmpty()
    if(turns.isNotEmpty()) {
        var expanded by remember(id) { mutableStateOf(false) }
        TextButton(onClick={expanded=!expanded}) {
            Text(if(expanded)"收起本题追问" else "查看本题追问 · 这台平板")
        }
        if(expanded)QuestionMarkdown(turns,380)
    }
    StudyAction("存为项目笔记",sheet!=null && b.canLeaveLesson){
        sheet?.draft?.let { draft->
            // A late final explanation may have arrived after loading the ink.
            s.close(b)
            b.draft=draft.copy(source=NoteSource(draft.note.uid,prompt,feedback,null,null),answer=answer)
        }
    }
}

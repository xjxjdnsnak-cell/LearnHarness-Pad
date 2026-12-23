package local.learnharness.pad

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal data class NoteDraft(val note: Note, val source: NoteSource? = null,
                         val ink: Map<Long,Line> = emptyMap(), val camera: Camera? = null,
                         val answer:String="",val turns:String="",val resume:org.json.JSONObject?=null)

private val green = Color(0xff125f52)
private val soft = Color(0xfff1f7f5)
private val faint = Color(0xff59716c)
private val shape = RoundedCornerShape(14.dp)

private fun InkBoard.alert(message: String) = Toast.makeText(context,message,Toast.LENGTH_SHORT).show()

private fun InkBoard.openPaper(uid: String) {
    if (link.prompt.isNotEmpty()) { desk.selected=uid; libraryOpen=false; desk.side=Side.NOTES }
    else if (switchPage(uid)) libraryOpen = false
    else alert("请抬笔并等待保存完成")
}

@Composable
internal fun NoteHeader(b: InkBoard,note: Note) = key(note.uid) {
    var tab by remember { mutableStateOf(if (note.body.isEmpty()) "" else "正文") }
    LaunchedEffect(note.trash) {
        if (note.trash) {
            while (b.currentNote?.uid == note.uid && b.currentNote?.trash == true && !b.switchPage(""))
                kotlinx.coroutines.delay(150)
            b.alert("笔记已移入回收站，可在笔记库恢复")
        }
    }
    val src = b.source
    Column(Modifier.fillMaxWidth().background(soft).padding(horizontal=18.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Text(b.notebook.projects.resolve(note.project).name+"  /  "+note.title,
                Modifier.weight(1f),color=green,fontWeight=FontWeight.Bold,maxLines=1,overflow=TextOverflow.Ellipsis)
            if (b.figure != null) TextButton(onClick=b::locateFigure) { Text("定位题图") }
            fun toggle(label: String) { tab = if (tab == label) "" else label }
            if (note.body.isNotEmpty()) TextButton(onClick={ toggle("正文") }) { Text(if(tab=="正文") "收起正文" else "正文") }
            if (!src?.prompt.isNullOrBlank()) TextButton(onClick={ toggle("题干") }) { Text(if (tab=="题干") "收起题干" else "题干") }
            if (!src?.feedback.isNullOrBlank()) TextButton(onClick={ toggle("反馈") }) { Text(if (tab=="反馈") "收起反馈" else "AI 反馈") }
            TextButton(onClick={ if(note.uid in b.desk.drafts) b.desk.resume(note.uid){b.draft=it} else b.draft = NoteDraft(note) }) { Text("编辑笔记") }
            TextButton(onClick={ b.openPaper("") }) { Text("自由草稿") }
        }
        if (src != null && tab.isNotEmpty()) key(tab) {
            when (tab) {
                "题干" -> QuestionMarkdown(src.prompt,200)
                "正文" -> if (note.body.isNotEmpty()) QuestionMarkdown(note.body,200)
                else -> QuestionMarkdown(src.feedback,200)
            }
        }
    }
}

@Composable
internal fun NoteDialogs(b: InkBoard) {
    if (b.libraryOpen) Library(b)
    b.draft?.let { draft -> key(draft.note.uid) { Editor(b,draft) } }
}

@Composable
private fun Editor(b: InkBoard,draft: NoteDraft) {
    val book = b.notebook
    val note = draft.note
    val old=draft.resume
    var title by remember { mutableStateOf(old?.optString("title") ?: note.title) }
    var tags by remember { mutableStateOf(old?.optString("tags") ?: note.tags) }
    var body by remember { mutableStateOf(old?.optString("body") ?: note.body) }
    var preview by remember { mutableStateOf(false) }
    var project by remember { mutableStateOf(old?.optString("project") ?: note.project) }
    val desk=b.desk
    var includeInk by remember { mutableStateOf(old?.optBoolean("ink") ?: true) }
    var includeFeedback by remember { mutableStateOf(old?.optBoolean("feedback") ?: true) }
    var includeQuestion by remember { mutableStateOf(old?.optBoolean("question") ?: true) }
    var includeAnswer by remember { mutableStateOf(old?.optBoolean("answer") ?: true) }
    var includeDiscarded by remember { mutableStateOf(old?.optBoolean("discarded") ?: desk.prefs.getBoolean("discarded",false)) }
    var includeTurns by remember { mutableStateOf(old?.optBoolean("turns") ?: desk.prefs.getBoolean("turns",true)) }
    var confirm by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val editing = draft.source == null
    val copying = draft.camera != null
    val folder = book.projects.resolve(project)
    fun fields()=org.json.JSONObject().put("title",title).put("body",body).put("project",project).put("tags",tags)
        .put("ink",includeInk).put("feedback",includeFeedback).put("question",includeQuestion)
        .put("answer",includeAnswer).put("turns",includeTurns).put("discarded",includeDiscarded)
    val dirty=old!=null || title!=note.title || body!=note.body || project!=note.project || tags!=note.tags || copying
    val needsFlush by rememberUpdatedState(dirty)
    DisposableEffect(draft) {
        desk.flushEditor={ if (!saving && needsFlush) desk.save(draft,fields()) }
        onDispose { desk.flushEditor={} }
    }
    LaunchedEffect(fields().toString(),saving) {
        if (dirty && !saving) { kotlinx.coroutines.delay(500); desk.save(draft,fields()) }
    }
    val dismiss:()->Unit={
        if (!saving) {
            if (dirty) {
                saving=true
                desk.save(draft,fields(),failure={saving=false}) { b.draft=null; b.alert("草稿已保留，可在笔记中继续编辑") }
            } else { desk.forget(note.uid); b.draft=null }
        }
    }
    if(confirm) { AlertDialog(onDismissRequest={confirm=false},title={ Text("放弃未保存的修改？") },
        text={ Text("仅删除编辑草稿，保留已保存的笔记。") },
        confirmButton={ TextButton(onClick={ desk.forget(note.uid); b.draft=null }) { Text("放弃草稿") } },
        dismissButton={ TextButton(onClick={ confirm=false }) { Text("继续编辑") } }); return }
    AlertDialog(onDismissRequest=dismiss,containerColor=Color.White,
        title={ Text(if (editing) "编辑笔记" else if (copying) "存为笔记" else "新建笔记") },
        text={
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                OutlinedTextField(title,{ title=it.take(100) },Modifier.fillMaxWidth(),singleLine=true,label={ Text("笔记标题") })
                Text("所属项目",color=faint)
                var expanded by remember { mutableStateOf(false) }
                Box {
                    OutlinedButton(onClick={ expanded=true },modifier=Modifier.fillMaxWidth(),shape=shape) {
                        Text(folder.name,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis)
                        Text("选择  ▾")
                    }
                    DropdownMenu(expanded,{expanded=false},Modifier.heightIn(max=280.dp)) {
                        (book.projects+unfiled).forEach { p ->
                            DropdownMenuItem(text={Text(p.name)},onClick={project=p.id;expanded=false})
                        }
                    }
                }
                OutlinedTextField(tags,{ tags=it.take(180) },Modifier.fillMaxWidth(),singleLine=true,
                    label={ Text("标签 · 用空格或逗号分隔") })
                Row(verticalAlignment=Alignment.CenterVertically) {
                    Text("正文 · Markdown / 公式",Modifier.weight(1f),color=faint)
                    TextButton(onClick={preview=!preview},enabled=body.isNotEmpty()) {
                        Text(if(preview) "继续编辑" else "预览")
                    }
                }
                if (preview) QuestionMarkdown(body,220)
                else OutlinedTextField(body,{ body=it },Modifier.fillMaxWidth(),minLines=4,maxLines=10,
                    placeholder={Text("记录思路或补充说明…")},isError=body.length>BODY_LIMIT)
                if (body.length>BODY_LIMIT) Text("正文最多 $BODY_LIMIT 字符",color=Color.Red)
                if (copying) {
                    val src=requireNotNull(draft.source)
                    Text("另存独立副本 · 勾选要保存的内容",color=faint)
                    @Composable fun part(label:String,on:Boolean,toggle:(Boolean)->Unit) {
                        Row(verticalAlignment=Alignment.CenterVertically,modifier=Modifier.clickable { toggle(!on) }) {
                            Checkbox(on,toggle); Text(label, maxLines=2)
                        }
                    }
                    if(src.prompt.isNotBlank()) part("题干与题图 · "+src.prompt.take(60),includeQuestion){includeQuestion=it}
                    if(draft.ink.isNotEmpty()) part("手写过程 · ${draft.ink.size} 笔",includeInk){includeInk=it}
                    if(includeInk && draft.ink.values.any { it.role==StepRole.DISCARDED })
                        part("包含作废步骤",includeDiscarded){includeDiscarded=it}
                    if(draft.answer.isNotBlank()) part("答案 · "+draft.answer,includeAnswer){includeAnswer=it}
                    if(src.feedback.isNotBlank()) part("AI 反馈 · "+src.feedback.take(60),includeFeedback){includeFeedback=it}
                    if(draft.turns.isNotBlank()) part("追问记录",includeTurns){includeTurns=it}
                }
                if(desk.error.isNotEmpty()) Text(desk.error,color=Color.Red)
                if(old!=null) Text("已恢复本机草稿 · 原稿仍保留",color=green)
                if (book.error.isNotEmpty()) Text(book.error,color=Color.Red)
            }
        },
        dismissButton={ Row { if(dirty) TextButton(onClick={confirm=true},enabled=!saving){ Text("放弃修改") }; TextButton(onClick=dismiss,enabled=!saving) { Text(if(dirty) "保留草稿" else "取消") } } },
        confirmButton={
            Button(enabled=title.isNotBlank() && body.length<=BODY_LIMIT && !saving,onClick={
                saving=true
                val cleaned = tags.split(Regex("[，,\\s#]+")).filter(String::isNotBlank).distinct().joinToString(" ")
                val finalBody=listOf(body,if(includeAnswer && draft.answer.isNotBlank()) "**答案** "+draft.answer else "",
                    if(includeTurns) draft.turns else "").filter(String::isNotBlank).joinToString("\n\n")
                if(finalBody.length>BODY_LIMIT) { saving=false; b.alert("合计超过 $BODY_LIMIT 字，请精简或取消勾选追问"); return@Button }
                val updated = note.copy(title=title.trim(),tags=cleaned,project=folder.id,body=finalBody).changed()
                val done: (Boolean) -> Unit = { ok ->
                    saving=false
                    if (ok) {
                        desk.forget(note.uid)
                        if(copying) desk.prefs.edit().putBoolean("turns",includeTurns).putBoolean("discarded",includeDiscarded).apply()
                        b.draft=null
                        draft.camera?.let { b.rememberView(note.uid,it) }
                        if (!editing && !copying && b.link.prompt.isEmpty()) b.openPaper(note.uid)
                        else b.alert("已保存到「"+folder.name+"」")
                    }
                }
                if (draft.source == null) book.edit(note,updated,done)
                else {
                    val src=draft.source
                    val filtered=NoteSource(note.uid,if(includeQuestion) src.prompt else "",if(includeFeedback) src.feedback else "",
                        src.imageId.takeIf { includeQuestion },src.image.takeIf { includeQuestion })
                    book.create(updated,filtered,draft.ink.filterValues { includeInk && (includeDiscarded || it.role!=StepRole.DISCARDED) },done)
                }
            }) { Text(if (saving) "保存中" else if (editing || copying) "保存" else "创建") }
        })
}

@Composable
private fun Library(b: InkBoard) {
    val book=b.notebook
    val linked=b.link.prompt.isNotEmpty()
    var section by remember { mutableStateOf("最近编辑") }
    var project by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    val trash=section=="回收站"
    val active=book.items.filterNot { it.trash }
    val selected=book.projects.resolve(project)
    var cards by remember { mutableStateOf(b.desk.prefs.getBoolean("cards",false)) }
    var sort by remember { mutableIntStateOf(0) }
    var compare by remember { mutableStateOf("") }
    if(compare.isNotBlank()) ConflictDialog(book,compare) { compare="" }
    val visible=book.items.filter { n ->
        val folder=book.projects.resolve(n.project)
        n.trash==trash && (section!="我的收藏" || n.favorite) &&
            (section!="项目" || folder==selected) && n.matches(query,folder)
    }.sortedWith(when(sort){ 1 -> compareByDescending { book.meta[it.uid]?.created ?: it.modified }; 2 -> compareBy { it.title }; else -> compareByDescending { it.modified } })
    val date=remember { SimpleDateFormat("yyyy.MM.dd  HH:mm",Locale.CHINA) }
    Dialog(onDismissRequest={ b.libraryOpen=false },properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Surface(Modifier.fillMaxSize(),color=Color.White) {
            Row {
                Column(Modifier.fillMaxHeight().width(224.dp).background(soft)
                    .verticalScroll(rememberScrollState()).padding(14.dp)) {
                    Text("项目笔记",Modifier.padding(12.dp),fontWeight=FontWeight.Bold,fontSize=22.sp,color=green)
                    @Composable fun entry(name: String,count: Int,folder: Project? = null) {
                        val chosen=if (folder==null) name==section else section=="项目" && folder==selected
                        Surface(onClick={
                            section=if (folder==null) name else "项目"
                            project=folder?.id.orEmpty()
                            query=""
                        },shape=shape,color=if(chosen) green else Color.Transparent) {
                            Row(Modifier.fillMaxWidth().padding(12.dp),verticalAlignment=Alignment.CenterVertically) {
                                Text(name,Modifier.weight(1f),maxLines=2,overflow=TextOverflow.Ellipsis,
                                    color=if(chosen) Color.White else green,fontWeight=FontWeight.Medium)
                                Text("$count",color=if(chosen) Color.White else faint,fontSize=13.sp)
                            }
                        }
                    }
                    entry("最近编辑",active.size)
                    entry("我的收藏",active.count { it.favorite })
                    entry("回收站",book.items.size-active.size)
                    HorizontalDivider(Modifier.padding(vertical=14.dp))
                    Text("电脑项目",Modifier.padding(12.dp),fontSize=13.sp,color=faint)
                    (book.projects+unfiled).forEach { p -> entry(p.name,active.count { book.projects.resolve(it.project)==p },p) }
                    if (book.projects.isEmpty()) Text("在电脑创建顶层文件夹，再打开「手写 → 项目笔记」同步。",Modifier.padding(12.dp),color=faint,fontSize=13.sp)
                }
                Column(Modifier.weight(1f).fillMaxHeight().padding(22.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
                    Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                        Text(if(section=="项目") selected.name else section,Modifier.weight(1f),fontSize=21.sp,
                            maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Bold)
                        TextButton(onClick={ sort=(sort+1)%3 }) { Text(listOf("按编辑时间","按创建时间","按标题")[sort]) }
                        TextButton(onClick={cards=!cards;b.desk.prefs.edit().putBoolean("cards",cards).apply()}){Text(if(cards) "列表" else "卡片")}
                        if (linked || (b.currentNote==null && b.count>0))
                            TextButton(onClick=b::copyPaper,enabled=b.status=="已存本机") { Text(if(linked) "存为笔记" else "另存草稿") }
                        Button(onClick={
                            val n=Note(title="",project=if(section=="项目") selected.id else b.link.project)
                            b.draft=NoteDraft(n,NoteSource(n.uid,"","",null,null))
                        },shape=shape) { Text("＋ 新建笔记") }
                        TextButton(onClick={ b.libraryOpen=false }) { Text("关闭") }
                    }
                    OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),placeholder={Text("搜索标题、正文、标签或项目")},singleLine=true,
                        shape=shape,trailingIcon={if(query.isNotEmpty()) TextButton(onClick={query=""}) { Text("清空") }})
                    if (book.error.isNotEmpty()) Text(book.error,color=Color.Red)
                    Text(when {
                        linked -> "联动中 · 点击笔记在侧栏查阅 · ${book.waiting} 篇待确认 · ${book.conflicts.size} 项冲突"
                        trash -> "恢复后，笔记会回到所属项目。"
                        else -> "${book.waiting} 篇待确认 · ${book.conflicts.size} 项冲突 · 联动空闲时或打开电脑项目笔记时同步"
                    },color=faint,fontSize=13.sp)
                    if (visible.isEmpty() && b.desk.drafts.isEmpty()) Box(Modifier.fillMaxWidth().weight(1f),contentAlignment=Alignment.Center) {
                        Text(when {
                            query.isNotEmpty() -> "没有匹配的笔记"
                            trash -> "回收站为空"
                            section=="我的收藏" -> "点笔记旁的星号加入收藏"
                            else -> "还没有笔记，点「＋ 新建笔记」开始书写"
                        },color=faint)
                    }
                    LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                        if(!trash) items(b.desk.drafts.keys.toList()) { uid ->
                            TextButton(onClick={b.desk.resume(uid){ b.draft=it }}) { Text("继续编辑草稿 · "+b.desk.drafts[uid].orEmpty().ifBlank{"未命名"}) }
                        }
                        items(visible,key={it.uid}) { n ->
                            Surface(shape=shape,border=if(cards) BorderStroke(1.dp,Color(0xffdce8e5)) else null,
                                color=if(n.uid==b.currentNote?.uid) soft else Color.White) {
                                Row(Modifier.padding(10.dp),verticalAlignment=Alignment.CenterVertically) {
                                    if(n.count>0 || cards) Box(Modifier.size(if(cards) 132.dp else 62.dp).clickable(enabled=!trash){b.openPaper(n.uid)}) { NoteImage(book,n,true) }
                                    Column(Modifier.weight(1f).clickable(enabled=!trash) { b.openPaper(n.uid) }.padding(6.dp)) {
                                        NoteTitle(n,query)
                                        if(n.body.isNotBlank()) Highlight(n.body.take(160).replace("**","").replace("\n"," "),query,if(cards) 3 else 1)
                                        if(book.meta[n.uid]?.parent?.isNotBlank()==true)
                                            TextButton(onClick={compare=n.uid}){Text("对比并处理冲突")}
                                        Text(book.projects.resolve(n.project).name+"  ·  "+date.format(Date(n.modified))+"  ·  "+n.count+" 笔",
                                            color=faint,fontSize=12.sp)
                                        if(n.tags.isNotEmpty()) Text("#"+n.tags.replace(" ","  #"),color=green,fontSize=13.sp)
                                    }
                                    if (trash) TextButton(onClick={ book.edit(n,n.copy(trash=false)) }) { Text("恢复") }
                                    else {
                                        TextButton(onClick={ book.edit(n,n.copy(favorite=!n.favorite)) }) {
                                            Text(if(n.favorite) "★" else "☆",fontSize=23.sp,color=if(n.favorite) Color(0xffb16b09) else faint)
                                        }
                                        var actions by remember(n.uid){mutableStateOf(false)}
                                        Box {
                                            TextButton(onClick={actions=true}){Text("更多")}
                                            DropdownMenu(expanded=actions,onDismissRequest={actions=false}){
                                                DropdownMenuItem(text={Text("编辑")},onClick={
                                                    actions=false
                                                    if(n.uid in b.desk.drafts)b.desk.resume(n.uid){b.draft=it} else b.draft=NoteDraft(n)
                                                })
                                                DropdownMenuItem(text={Text("移入回收站",color=MaterialTheme.colorScheme.error)},onClick={
                                                    actions=false
                                                    if(n.uid!=b.currentNote?.uid || b.switchPage("")) book.edit(n,n.copy(trash=true))
                                                    else b.alert("请等待保存完成")
                                                })
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

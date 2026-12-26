package local.learnharness.pad

import android.graphics.BitmapFactory
import android.util.Base64
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.*

private val accent=Color(0xff294e88)
private val paper=Color(0xffeff3fa)
internal fun syncSummary(b:InkBoard):String {
    val link=b.link
    if(link.prompt.isEmpty()) return if(b.notebook.waiting>0) "${b.notebook.waiting} 篇待同步" else "同步详情"
    return when {
        !link.connected -> "等待重连"
        b.count==0 -> "本题暂无笔迹"
        link.acknowledged==b.stamp && b.saveLabel=="已存本机" -> "✓ 电脑已收 ${b.count} 笔"
        else -> "手写待同步"
    }
}

private fun connectionHelp(link:PadLink)=when {
    link.standby -> "已连接 · 电脑尚未准备题目，请在电脑打开可作答的题目。"
    link.connected -> "题目已就绪 · 请保持电脑唤醒、会话和手写侧栏打开。"
    link.prompt.isNotBlank() || link.wireless.paired -> "暂时联系不到做题窗口，可继续书写。请检查网络及电脑是否唤醒、手写侧栏是否打开。"
    else -> "出门前请在电脑打开题目和手写侧栏，待平板出现题目后保持电脑唤醒。"
}

@Composable
internal fun StartGuide(b:InkBoard) {
    val d=b.desk
    val link=b.link
    if(link.prompt.isNotEmpty() || (link.standby && (link.lesson.demo!=null || link.lesson.check!=null))) {
        LaunchedEffect(Unit) { d.welcome=false; d.help=false }
        return
    }
    val relay=link.wireless
    if(d.help) {
        AlertDialog(onDismissRequest={d.help=false},title={Text("连接电脑学习")},text={
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)) {
                Text(connectionHelp(link))
                if(!relay.paired)Text("已接数据线？授权 USB 调试后，在电脑打开题目并点「手写」，不用扫码。",fontSize=14.sp)
                PairControls(relay)
                if(!relay.local && !relay.roaming && relay.wide) Text("跨网 · "+if(relay.enabled) relay.status else "已关闭")
                HorizontalDivider()
                if(relay.paired)Text("USB 备用 · 连接数据线并授权 USB 调试，在电脑「手写」切到 USB。",fontSize=14.sp)
                if(relay.paired && !relay.enabled) TextButton(onClick={relay.toggle(true)}){Text("开启无线连接")}
                Text("保持平板在前台。局域网模式不会自动改用跨网连接。若连不上，请检查两端网络、热点隔离和电脑防火墙。",fontSize=14.sp)
            }
        },confirmButton={TextButton(onClick={d.help=false}){Text("返回画布")}})
    } else if(d.welcome && !b.libraryOpen && b.draft==null) {
        var skip by remember { mutableStateOf(false) }
        fun finish() { d.welcome=false; d.prefs.edit().putBoolean("skip",skip).apply() }
        AlertDialog(onDismissRequest={finish()},title={Text("开始书写")},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
                Button(onClick={finish()},modifier=Modifier.fillMaxWidth().height(52.dp),shape=RoundedCornerShape(10.dp)){Text("自由书写")}
                OutlinedButton(onClick={finish();d.help=true},modifier=Modifier.fillMaxWidth().height(52.dp),shape=RoundedCornerShape(10.dp)){Text("连接电脑做题")}
                OutlinedButton(onClick={finish();b.libraryOpen=true},modifier=Modifier.fillMaxWidth().height(52.dp),shape=RoundedCornerShape(10.dp)){Text("项目笔记")}
                if(d.drafts.isNotEmpty()) Text("有 ${d.drafts.size} 份编辑草稿可在笔记中恢复",color=accent)
            }
        },confirmButton={ Row(verticalAlignment=Alignment.CenterVertically) {
            Checkbox(skip,{skip=it}); Text("下次直接进入画布")
        } })
    }
}

@Composable
internal fun StudyPanel(b:InkBoard,modifier:Modifier=Modifier) {
    val d=b.desk
    val panel=d.side ?: return
    val cfg=LocalConfiguration.current
    val full=cfg.screenWidthDp<740 || cfg.screenHeightDp>cfg.screenWidthDp
    val pixels=cfg.screenWidthDp*LocalDensity.current.density
    BackHandler { d.side=null }
    Row(modifier.fillMaxHeight().width((cfg.screenWidthDp*(if(full) .88f else d.width)).dp).background(paper)) {
        if(!full) Box(Modifier.width(12.dp).fillMaxHeight().pointerInput(pixels) {
            detectHorizontalDragGestures { _,dx -> d.width=(d.width-dx/pixels).coerceIn(.28f,.57f) }
        },contentAlignment=Alignment.Center) { Box(Modifier.width(4.dp).height(60.dp).background(Color(0xff8da7cf),RoundedCornerShape(6.dp))) }
        Column(Modifier.fillMaxSize().padding(10.dp),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically) {
                Text(panel.title,Modifier.weight(1f),color=accent,fontWeight=FontWeight.Bold,fontSize=19.sp)
                TextButton(onClick={d.side=null}) { Text("关闭") }
            }
            key(panel,b.pageId) {
                when(panel) {
                    Side.NOTES -> Reader(b)
                    Side.HISTORY -> Turns(b)
                    Side.FEEDBACK -> b.link.feedback.current?.let { QuestionMarkdown(it.text,900,b.link.quotes,it) }
                    Side.PREVIEW -> Preview(b)
                    Side.STATUS -> Status(b)
                }
            }
        }
    }
}

@Composable private fun Status(b:InkBoard) {
    val l=b.link
    val book=b.notebook
    Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(14.dp)) {
        if(l.wireless.paired && !(l.connected && l.transport=="USB")) Text(l.wireless.status+l.wireless.latency.let{if(it>=0)" · $it ms" else ""})
        Text("本机 · ${b.saveLabel} · ${b.count} 笔")
        Text(connectionHelp(l))
        StudyAccessRow(l.wireless.access)
        if(l.hostVersion.isNotEmpty())Text("电脑插件 v"+l.hostVersion)
        if(l.connected)Text(syncSummary(b))
        Text("提交 · "+l.submissionLabel.ifBlank { "尚未提交" })
        if(l.written.kind.isNotEmpty()) Text("输入 · "+if(l.written.synced && l.connected) "与电脑一致" else "等待同步")
        Text("笔记 · ${book.waiting} 篇待确认 · ${book.conflicts.size} 项冲突")
        if(book.lastSync>0) Text("最近确认 "+SimpleDateFormat("MM-dd HH:mm:ss",Locale.CHINA).format(Date(book.lastSync)))
        if(book.waiting>0) Text(if(l.wireless.access.shared)"空闲时自动同步，也可在电脑打开「手写 → 项目笔记」。"
            else "笔记已留在本机。允许项目笔记后才会同步。")
        if(b.desk.error.isNotBlank()) Text(b.desk.error,color=Color.Red)
        if(b.status.contains("失败") || book.waiting>0 && l.wireless.access.shared)
            Button(onClick={b.retrySave(); b.desk.retry++}) { Text("重试保存与同步") }
        if(book.conflicts.isNotEmpty()) TextButton(onClick={b.libraryOpen=true}) { Text("查看冲突") }
    }
}

@Composable private fun ColumnScope.Preview(b:InkBoard) {
    val link=b.link
    val stamp=b.stamp
    val label=b.saveLabel
    val summary=link.answerSummary()
    val valid=label=="已存本机" && b.canSubmit()
    var image by remember(stamp,label) { mutableStateOf<RegionImage?>(null) }
    var error by remember(stamp,label) { mutableStateOf("") }
    Text("答案 · "+summary.ifBlank { when { b.roles.final>0 -> "手写解法"; b.roles.draft>0 && link.written.kind=="text" -> "手写稿"; else -> "未填写" } },maxLines=4)
    Text("最终解法 ${b.roles.final} · 草稿 ${b.roles.draft} · 作废 ${b.roles.discarded}",fontSize=14.sp)
    TextButton(onClick=b::flipRoles){ Text(if(b.showRoles) "恢复原色" else "查看分类 · 紫为最终，蓝为草稿，红为作废") }
    DisposableEffect(Unit) { onDispose { if(b.showRoles) b.flipRoles() } }
    LaunchedEffect(stamp,valid) {
        if(!valid || b.count==0) return@LaunchedEffect
        val result=runCatching {
            val frame=b.snapshot(b.pageId,"")
            withContext(Dispatchers.Default) { decodePicture(frame.encode(true).getString("png")) }
        }
        image=result.getOrNull()
        error=result.exceptionOrNull()?.message.orEmpty()
    }
    Box(Modifier.weight(1f).fillMaxWidth().background(Color.White),contentAlignment=Alignment.Center) {
        val pic=image
        when {
            !valid -> Text("等待笔迹保存")
            b.count==0 -> Text("本次无手写附件")
            error.isNotEmpty() -> Text(error)
            pic!=null -> key(pic) { ZoomPicture(pic,0) }
            else -> CircularProgressIndicator()
        }
    }
    val c=link.answers.choices
    val w=link.written
    val allowed=if(c!=null) c.ready && c.selected.isNotEmpty() && link.answers.pending==null && !link.answers.uncertain
        else w.canSubmit(b) && w.kind.isNotEmpty()
    Button(enabled=valid && link.connected && allowed && !link.handIns.waiting && !link.checking &&
        link.confidence.pending==null && !link.answers.accepted && (b.count==0 || image!=null),
        onClick={
            if(b.stamp==stamp && b.canSubmit() && summary==link.answerSummary()) {
                if(c!=null) link.answers.tap(c.token,AnswerControl.SUBMIT) else w.submit(stamp)
                b.desk.side=null
            }
        }) {Text("确认提交")}
}
internal fun decodePicture(base64:String):RegionImage {
    val bytes=Base64.decode(base64,Base64.NO_WRAP)
    return RegionImage(requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)),0)
}

@Composable private fun ColumnScope.Reader(b:InkBoard) {
    val d=b.desk
    val book=b.notebook
    val note=book.items.find { it.uid==d.selected && !it.trash }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableIntStateOf(0) }
    if(note==null) {
        val hits=searchNotes(book,query,false)
        OutlinedTextField(query,{query=it},label={Text("搜索笔记、题干或讲解")},singleLine=true)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            listOf("最近","收藏","本项目").forEachIndexed { i,s ->
                FilterChip(filter==i,{filter=i},{Text(s)})
            }
        }
        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            val notes=book.items.filter { !it.trash && (filter!=1 || it.favorite) && (filter!=2 || it.project==b.link.project) &&
                (query.isBlank() || it.uid in hits) }
            if(notes.isEmpty()) item { Text("没有匹配的本机笔记") }
            items(notes,key={it.uid}) { n ->
                Surface(onClick={d.openedHit=hits[n.uid]?.let { n.uid to it };d.selected=n.uid},shape=RoundedCornerShape(14.dp),color=Color.White) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        NoteTitle(n,query)
                        hits[n.uid]?.let { Text(it.description,maxLines=2,fontSize=13.sp) }
                        Text("${n.count} 笔 · "+n.tags,fontSize=13.sp)
                    }
                }
            }
        }
    } else {
        TextButton(onClick={d.selected=""}) { Text("‹ 全部笔记    只读") }
        val scroll=rememberScrollState(d.prefs.getInt("scroll."+note.uid,0))
        DisposableEffect(note.uid) { onDispose { d.prefs.edit().putInt("scroll."+note.uid,scroll.value).apply() } }
        Column(Modifier.weight(1f).verticalScroll(scroll),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            NoteTitle(note,"")
            d.openedHit?.takeIf { it.first==note.uid }?.let { Text(it.second.description,color=accent) }
            val src by produceState<NoteSource?>(null,note.uid) { value=withContext(Dispatchers.IO){book.source(note.uid)} }
            if(note.body.isNotEmpty()) QuestionMarkdown(note.body,500)
            src?.let {
                if(it.prompt.isNotEmpty()) QuestionMarkdown(it.prompt,300)
                if(it.feedback.isNotEmpty()) QuestionMarkdown(it.feedback,500)
            }
            if(note.count>0 || src?.image!=null) Box(Modifier.fillMaxWidth().height(340.dp)) { NoteImage(book,note,false) }
        }
    }
}

@Composable private fun ColumnScope.Turns(b:InkBoard) {
    val desk=b.desk
    val link=b.link
    val page=b.pageId
    val turns by produceState<List<JSONObject>>(emptyList(),page,desk.revision) {
        value=withContext(Dispatchers.IO){desk.readTurns(page)}
    }
    var selected by remember { mutableStateOf("") }
    var follow by remember { mutableStateOf("") }
    val turn=turns.find { it.optString("id")==selected }
    if(turn==null) {
        if(turns.isEmpty()) Text("圈选题干、反馈或笔迹后发送追问，回答会保存在本机。")
        LazyColumn(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            items(turns.reversed()) { item ->
                Surface(onClick={selected=item.getString("id")},color=Color.White,shape=RoundedCornerShape(12.dp)) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(item.optString("question"),fontWeight=FontWeight.Bold)
                        Text(item.optString("answer").ifBlank { item.optString("error").ifBlank { "等待回答或已中断" } },maxLines=3)
                    }
                }
            }
        }
        return
    }
    TextButton(onClick={selected=""}) { Text("‹ 全部追问") }
    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)) {
        QuestionMarkdown(turn.markdown(),550)
        Text("提问时的引用",fontWeight=FontWeight.Bold)
        val bundle by produceState("",page,selected,desk.revision) {
            value=turn.optString("bundle").ifEmpty { withContext(Dispatchers.IO){desk.reference(page,selected)} }
        }
        val kind=turn.optString("kind")
        val mixed=if(kind=="mixed" && bundle.isNotEmpty()) JSONObject(bundle) else null
        val items=if(kind=="quotes" && bundle.isNotBlank()) JSONArray(bundle) else mixed?.optJSONArray("items")
        if(items!=null) for(i in 0 until items.length()) {
            val excerpt=items.getJSONObject(i)
            if(excerpt.has("text")) QuestionMarkdown("**引用 ${i+1}** "+excerpt.getString("text"),200)
        }
        val images=if(kind=="images" && bundle.isNotBlank()) JSONArray(bundle) else mixed?.optJSONArray("images")
        if(images!=null) {
            var index by remember(selected) { mutableIntStateOf(0) }
            Row(Modifier.horizontalScroll(rememberScrollState())) {
                for(i in 0 until images.length()) TextButton(onClick={index=i}) {Text(if(i==0) "上下文图" else "局部 $i")}
            }
            key(selected,index) {
                val image by produceState<RegionImage?>(null) { value=withContext(Dispatchers.Default){decodePicture(images.getString(index))} }
                image?.let { Box(Modifier.fillMaxWidth().height(235.dp)){ZoomPicture(it,index)} }
            }
            turn.optString("refs").split(";").forEachIndexed { n,ref ->
                val pos=ref.split(",").mapNotNull { it.toFloatOrNull() }
                if(pos.size==2) TextButton(onClick={b.locate(pos[0],pos[1])}) {Text("定位当前画布 · 第 ${n+1} 处")}
            }
        }
        TextButton(onClick={
            val note=Note(title=turn.optString("question").take(80),project=link.project,body=turn.markdown())
            b.draft=NoteDraft(note,NoteSource(note.uid,link.prompt,"",null,null))
        }) { Text("加入笔记") }
        OutlinedTextField(follow,{follow=it.take(1000)},label={Text("继续追问")})
        Button(enabled=follow.isNotBlank() && link.connected && !link.quotes.chat.busy && bundle.isNotBlank(),
            onClick={link.quotes.chat.again(link,turn.put("bundle",bundle),follow);follow="";selected=""}) {Text("带原引用发送")}
    }
}

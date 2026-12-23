package local.learnharness.pad

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import org.json.JSONArray
import org.json.JSONObject

internal data class Excerpt(val from: String,val text: String,val region: Region? = null) {
    val label get() = when (from) { "prompt" -> "题干"; "feedback" -> "AI 反馈"; else -> "草稿" }
}

// Keep receiving live updates in FeedbackState. Only the displayed version is
// frozen, from the first pen-down until the last reference is dismissed.
internal class ReaderQuotes {
    val items=mutableStateListOf<Excerpt>()
    val chat=PictureChat()
    val inkNumbers get() = items.mapIndexedNotNull { i,item -> if (item.region!=null) i+1 else null }
    val mixed get() = items.any { it.region!=null } && items.any { it.region==null }
    fun supported(link: PadLink) = when {
        mixed -> link.supportsMixed
        inkNumbers.isEmpty() -> link.supportsQuotes
        else -> true
    }
    private var ticket=0
    var frozen by mutableStateOf(false)
        private set
    var snapshot by mutableStateOf<Feedback?>(null)
        private set
    var message by mutableStateOf("")
    var preview by mutableStateOf(false)

    fun begin(visible: Feedback?): Int {
        if (snapshot==null) {
            snapshot=visible
            frozen=true
        }
        message=""
        return ++ticket
    }

    fun finish(stamp: Int,from: String,text: String) {
        if (stamp!=ticket || !frozen) return
        val item=Excerpt(from,text.trim())
        message=when {
            item.text.isEmpty() -> "没圈到内容，请圈住文字或公式"
            item.text.length>3000 -> "内容太长，请缩小圈选范围"
            else -> add(item)
        }
        if (items.none { it.region==null }) {
            frozen=false
            snapshot=null
        }
    }

    private fun add(item: Excerpt): String {
        if (items.size>=MAX_REGIONS) return "最多引用 $MAX_REGIONS 处"
        if (item in items) return "已引用这处内容"
        chat.reset(keepInput=true)
        items.add(item)
        return ""
    }

    fun addRegion(region: Region) {
        message=add(Excerpt("ink","",region))
    }

    fun remove(index: Int) {
        if (chat.busy || index !in items.indices) return
        items.removeAt(index)
        if (items.isEmpty()) clear() else {
            message=""
            chat.reset(keepInput=true)
            if (items.none { it.region==null }) {
                frozen=false
                snapshot=null
            }
        }
    }

    fun clear() {
        ticket++
        frozen=false
        snapshot=null
        message=""
        items.clear()
        chat.reset()
        preview=false
    }

    fun encode()=JSONArray().apply {
        for (item in items) put(JSONObject().put("from",item.from).apply {
            if (item.region==null) put("text",item.text)
        })
    }.toString()
}

private val accent=Color(0xff125f52)
private val curved=RoundedCornerShape(12.dp)

@Composable
internal fun QuoteBar(link: PadLink, visible: Boolean, addInk: () -> Unit) {
    val quotes=link.quotes
    val last=quotes.items.lastOrNull()
    if (last==null) {
        if(visible && quotes.message.isNotBlank()) Text(quotes.message,color=accent,fontSize=12.sp)
        return
    }
    BackHandler(enabled=!quotes.preview) { quotes.clear() }
    Column(Modifier.fillMaxWidth().padding(vertical=4.dp).clip(curved).background(Color(0xffdff1e9))
        .padding(horizontal=8.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically){
        Text("已圈 ${quotes.items.size} 处",color=accent,fontWeight=FontWeight.Bold)
        Text(quotes.message.ifEmpty { "${last.label} · ${last.text}" },Modifier.weight(1f).padding(horizontal=10.dp),
            maxLines=1,overflow=TextOverflow.Ellipsis,color=accent,fontSize=14.sp)
        }
        Row(Modifier.horizontalScroll(rememberScrollState())){
        TextButton(onClick={ quotes.clear() }) { Text("取消") }
        TextButton(onClick=addInk) { Text("加选草稿") }
        Button(onClick={ quotes.preview=true },shape=curved) { Text("预览追问") }
        }
    }
    if (quotes.preview) QuoteDialog(link)
}

@Composable
internal fun QuoteDialog(link: PadLink, session: RegionCapture?=null, exit: ()->Unit=link.quotes::clear) {
    val quotes=link.quotes
    val chat=quotes.chat
    val items=quotes.items.toList()
    val source=remember(session,items) { session?.snapshot() }
    // -1 is the ordered list, 0 is the overview, 1..N index image crops only.
    var tab by remember(items) { mutableIntStateOf(if (items.all { it.region!=null }) 0 else -1) }
    val remove: (Int)->Unit = { if (session!=null) session.remove(it) else quotes.remove(it) }
    val back={ if (!chat.busy) quotes.preview=false }
    Dialog(onDismissRequest=back,properties=DialogProperties(usePlatformDefaultWidth=false)) {
        Column(Modifier.fillMaxWidth(.94f).fillMaxHeight(.91f).clip(RoundedCornerShape(22.dp))
            .background(Color(0xffeef4f2)).padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                Text("引用追问",color=accent,fontSize=21.sp,fontWeight=FontWeight.Bold)
                Text(when {
                    link.prompt.isBlank() -> "仅本机预览 · 联动电脑题目后可追问"
                    !link.connected -> "连接中断 · 等待电脑重连"
                    !quotes.supported(link) -> "请更新电脑端平板手写插件"
                    source!=null -> "发送题干、${items.size} 处引用及草稿上下文图 · 不提交答案"
                    else -> "发送本题题干和 ${quotes.items.size} 处引用 · 不提交答案"
                },Modifier.weight(1f),fontSize=13.sp,color=accent)
                TextButton(onClick=back,enabled=!chat.busy) { Text("继续圈选") }
                Button(onClick=exit,enabled=!chat.busy,shape=curved) {
                    Text(if (link.prompt.isBlank()) "返回书写" else "返回做题")
                }
            }
            if (chat.phase.isNotEmpty() || source!=null) Row(Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                if (chat.phase.isNotEmpty())
                    FilterChip(selected=chat.reading,onClick={ chat.reading=true },label={ Text("AI 回答") })
                if (source==null || quotes.mixed)
                    FilterChip(selected=!chat.reading && tab<0,onClick={ chat.reading=false; tab=-1 },
                        label={ Text("全部引用") })
                if (source!=null) for (i in 0..source.regions.size) {
                    FilterChip(selected=!chat.reading && tab==i,onClick={ chat.reading=false; tab=i },
                        label={ Text(if (i==0) "上下文图" else "草稿 ${source.numbers[i-1]}") })
                }
            }
            if (chat.reading) AnswerPanel(chat,link)
            else if (source!=null && tab>=0) key(source,tab) { ImagePanel(source,tab,chat,remove) }
            else Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement=Arrangement.spacedBy(10.dp)) {
                items.forEachIndexed { i,item ->
                    key(item) {
                        Column(Modifier.fillMaxWidth().clip(curved).background(Color.White)
                            .padding(horizontal=16.dp,vertical=6.dp)) {
                            Row(verticalAlignment=Alignment.CenterVertically) {
                                Text("引用 ${i+1} · ${item.label}",Modifier.weight(1f),color=accent,fontWeight=FontWeight.Bold)
                                if (!chat.busy) TextButton(onClick={ remove(i) }) { Text("移除",color=Color(0xffa1392e)) }
                            }
                            if (item.region==null) QuestionMarkdown(item.text,280)
                            else if (source!=null) {
                                val local=source.numbers.indexOf(i+1)+1
                                val thumb by produceState<RegionImage?>(null,source,local) {
                                    value=withContext(Dispatchers.Default) { source.render(local,420f) }
                                }
                                Row(Modifier.fillMaxWidth().clickable { tab=local }.height(85.dp),
                                    verticalAlignment=Alignment.CenterVertically) {
                                    thumb?.let { Image(it.bitmap.asImageBitmap(),"草稿 ${i+1}",Modifier.weight(1f)) }
                                    Text("查看高清局部",color=accent,fontSize=14.sp)
                                }
                            }
                        }
                    }
                }
            }
            if (link.prompt.isNotEmpty()) AskControls(chat,link,source)
        }
    }
}

package local.learnharness.pad

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val green = Color(0xff125f52)
private val subtle = Color(0xff516c67)
private val corner = RoundedCornerShape(12.dp)

@Composable
internal fun RegionToolbar(session: RegionCapture, link: PadLink, exit: () -> Unit) {
    val refs=session.quotes
    val count=refs.items.size
    val free=session.pointer<0
    BackHandler(enabled=!refs.preview) { exit() }
    Row(Modifier.fillMaxWidth().background(Color(0xffedf7f4)).padding(horizontal=14.dp,vertical=6.dp)
        .height(48.dp),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        TextButton(onClick=exit) { Text("退出圈选") }
        Text("已圈 $count 处",color=green,fontWeight=FontWeight.Bold)
        Text(refs.message.ifEmpty {
            when {
                link.prompt.isEmpty() -> "仅本机预览 · 连接电脑题目后可向 AI 追问"
                count==0 -> "可同时圈选题干、AI 反馈和草稿"
                else -> refs.items.mapIndexed { i,item -> "${i+1} ${item.label}" }.joinToString("  ·  ")
            }
        },Modifier.weight(1f).horizontalScroll(rememberScrollState()),maxLines=1,
            fontSize=14.sp,color=if (refs.message.isEmpty()) subtle else Color(0xff9c4420))
        TextButton(onClick={ session.remove(count-1) },enabled=free && count>0) { Text("撤销上圈") }
        Button(onClick={ refs.preview=true },enabled=free && count>0,shape=corner) {
            Text(if (link.prompt.isEmpty()) "预览图片" else "预览追问",fontWeight=FontWeight.Bold)
        }
    }
    if (refs.preview && count>0) QuoteDialog(link,session,exit)
}

@Composable
internal fun ColumnScope.ImagePanel(source: CaptureSource, index: Int, chat: PictureChat, remove: (Int)->Unit) {
    var image by remember { mutableStateOf<RegionImage?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(source,index) {
        try {
            image = withContext(Dispatchers.Default) { source.render(index) }
        } catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { failed=true }
    }
    Box(Modifier.fillMaxWidth().weight(1f).clip(corner).background(Color.White),contentAlignment=Alignment.Center) {
        val picture = image
        when {
            failed -> Text("预览生成失败，请返回重新圈选",color=subtle)
            picture != null -> ZoomPicture(picture,if (index==0) 0 else source.numbers[index-1])
            else -> CircularProgressIndicator()
        }
    }
    Row(Modifier.fillMaxWidth().heightIn(min=44.dp),verticalAlignment=Alignment.CenterVertically) {
        val info = image?.let {
            "${it.bitmap.width} × ${it.bitmap.height} px" +
                (if (it.discarded>0) "   ·   淡色为作废笔迹" else "")
        }.orEmpty()
        Text(info,Modifier.weight(1f),fontSize=13.sp,color=subtle)
        Text("双指缩放 · 双击放大或复位",fontSize=13.sp,color=subtle)
        if (index>0 && !chat.busy) TextButton(onClick={ remove(source.numbers[index-1]-1) }) {
            Text("移除此圈",color=Color(0xffa1392e))
        }
    }
}

@Composable
internal fun ColumnScope.AnswerPanel(chat: PictureChat, link: PadLink) {
    Column(Modifier.weight(1f).fillMaxWidth().clip(corner).background(Color.White).padding(16.dp),
        verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text(when(chat.phase) {
            "packing" -> "正在生成图片…"
            "upload" -> if (chat.quoting) "正在发送引用…" else "正在传输图片 · ${chat.percent}%"
            "waiting" -> if (chat.quoting) "AI 正在阅读引用…" else "AI 正在看图…"
            "streaming" -> "AI 正在回答…"
            "stopping" -> "正在停止…"
            "stopped" -> if (link.connected) "已停止" else "已停止接收 · 重连后通知电脑"
            "error" -> chat.error
            else -> "回答完成 · 可继续追问"
        },color=if (chat.error.isEmpty()) green else Color(0xffa1392e),fontWeight=FontWeight.Bold)
        var expanded by remember(chat.question){mutableStateOf(false)}
        Text(chat.question,Modifier.fillMaxWidth().clip(corner).background(Color(0xffeff5f3))
            .clickable {expanded=!expanded}.padding(12.dp),color=subtle,maxLines=if(expanded)6 else 2,
            overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        if (chat.answer.isNotEmpty()) key(chat.question) { QuestionMarkdown(chat.answer,980) }
    }
}

@Composable
internal fun AskControls(chat: PictureChat, link: PadLink, source: CaptureSource? = null) {
    val scope=rememberCoroutineScope()
    val focus=LocalFocusManager.current
    if (!chat.busy) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
        horizontalArrangement=Arrangement.spacedBy(10.dp), verticalAlignment=Alignment.CenterVertically) {
        val options=listOf("这一步为什么？","这几处有什么关系？","我哪里算错了？","只给提示")
        for (option in options) {
            Text(option,Modifier.clip(corner).background(Color.White).clickable { chat.input=option }
                .padding(horizontal=14.dp,vertical=9.dp),fontSize=14.sp,color=green)
        }
        if (chat.phase=="error" || chat.phase=="stopped")
            TextButton(onClick={ chat.input=chat.question }) { Text("填回问题") }
        if (chat.previous.isNotEmpty())
            TextButton(onClick={ chat.showHistory=true }) { Text("之前的回答") }
    }
    if (chat.showHistory) AlertDialog(onDismissRequest={ chat.showHistory=false },
        title={ Text("本次追问") },text={ QuestionMarkdown(chat.previous,420) },
        confirmButton={ TextButton(onClick={ chat.showHistory=false }) { Text("关闭") } })
    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(12.dp)) {
        if (chat.busy) {
            Text(if (chat.quoting) "可切换到引用对照查看" else "可切换到图片对照查看",Modifier.weight(1f),color=subtle,fontSize=14.sp)
            OutlinedButton(onClick={ chat.stop(link.connected) },shape=corner) { Text("停止生成") }
        } else {
            OutlinedTextField(value=chat.input,onValueChange={ chat.input=it.take(1000) },
                placeholder={ Text("输入问题，可用编号指明位置") },maxLines=2,
                modifier=Modifier.weight(1f),shape=corner)
            Button(onClick={ focus.clearFocus(); chat.send(scope,source,link) },shape=corner,
                modifier=Modifier.height(52.dp),
                enabled=link.connected && link.askToken.isNotBlank() && link.quotes.supported(link) &&
                    chat.input.isNotBlank()) { Text("发送追问") }
        }
    }
}

@Composable
internal fun ZoomPicture(picture: RegionImage, index: Int) {
    var zoom by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(Modifier.fillMaxSize().clipToBounds()
        .pointerInput(Unit) {
            detectTapGestures(onDoubleTap = { point ->
                if (zoom>1f) { zoom=1f; offset=Offset.Zero }
                else { zoom=2f; offset=Offset(size.width/2f,size.height/2f)-point }
            })
        }
        .pointerInput(Unit) {
            detectTransformGestures { center,pan,factor,_ ->
                val next=(zoom*factor).coerceIn(1f,8f)
                val focus=center-Offset(size.width/2f,size.height/2f)
                val target=focus+(offset-focus)*(next/zoom)+pan
                val x=size.width*(next-1)/2
                val y=size.height*(next-1)/2
                offset=Offset(target.x.coerceIn(-x,x),target.y.coerceIn(-y,y))
                zoom=next
            }
        }) {
        Image(remember(picture) { picture.bitmap.asImageBitmap() }, if (index==0) "圈选上下文图" else "高清局部图 $index",
            modifier=Modifier.fillMaxSize().graphicsLayer {
                scaleX=zoom; scaleY=zoom; translationX=offset.x; translationY=offset.y
            }, contentScale=ContentScale.Fit)
    }
}

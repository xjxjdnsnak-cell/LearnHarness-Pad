package local.learnharness.pad

import android.os.Bundle
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.zIndex
import androidx.compose.ui.window.Dialog
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.*
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

private val navy = Color(0xff294e88)
private val ink = Color(0xff202b40)
private val paleBlue = Color(0xffe2ebfa)
private val muted = Color(0xff5b687f)
private val rule = Color(0xffdee4ee)
private val curve = RoundedCornerShape(12.dp)
private enum class QuestionPane { PROMPT, FEEDBACK, CLOSED }

class MainActivity : ComponentActivity() {
    private lateinit var board: InkBoard
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        board = InkBoard(this)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = navy, surface = Color.White, onSurface = ink,
                secondaryContainer = paleBlue, onSecondaryContainer = navy, surfaceContainerHigh = Color.White,
                surfaceContainer = Color(0xfff6f8fc), outline = Color(0xff8290a7), outlineVariant = rule,
                onSurfaceVariant = muted, error = Color(0xff9e473c)),
                shapes = Shapes(small=RoundedCornerShape(8.dp),medium=curve,large=RoundedCornerShape(16.dp),extraLarge=RoundedCornerShape(18.dp)),
                typography = Typography(bodyLarge=androidx.compose.ui.text.TextStyle(fontSize=16.sp,lineHeight=25.sp),
                    bodyMedium=androidx.compose.ui.text.TextStyle(fontSize=14.sp,lineHeight=22.sp))) {
                val cfg=androidx.compose.ui.platform.LocalConfiguration.current
                val overlay=cfg.screenWidthDp<740 || cfg.screenHeightDp>cfg.screenWidthDp
                Box(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding().imePadding()) {
                Column(Modifier.fillMaxSize()) {
                val link=board.link
                val reply=link.quotes.snapshot ?: link.feedback.current
                var pane by remember(board.pageId,link.prompt,reply?.id) {
                    mutableStateOf(if(reply==null) QuestionPane.PROMPT else QuestionPane.FEEDBACK)
                }
                val previous=pane==QuestionPane.FEEDBACK && reply==null && link.feedback.previous!=null
                val study=link.prompt.isNotEmpty()
                val side=study && cfg.screenWidthDp>=740 && (board.desk.side==null || overlay)
                val split=side && pane!=QuestionPane.CLOSED
                val choicesInRail=split && link.answers.choices!=null && !previous
                if(previous) ReviewControls(board) { pane=QuestionPane.PROMPT }
                else if(!board.options.bottom) Toolbar(board)
                Row(Modifier.fillMaxWidth().weight(1f)) {
                if(split) {
                    Column(Modifier.width((cfg.screenWidthDp*.31f).coerceIn(320f,440f).dp)
                        .fillMaxHeight().background(Color(0xfff6f8fc))) {
                        Box(Modifier.weight(1f)) { QuestionStrip(board,pane,true) { pane=it } }
                        if(choicesInRail) AnswerDock(board,compact=true)
                    }
                    VerticalDivider(color=rule)
                }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    if (!previous && board.math.opened && !board.options.bottom && board.capture == null) MathStrip(board)
                    if(study && !side && (board.desk.side==null || overlay)) QuestionStrip(board,pane,false) { pane=it }
                    board.currentNote?.let { NoteHeader(board,it) }
                    HorizontalDivider(color = rule)
                    Box(Modifier.fillMaxWidth().weight(1f)) {
                        AndroidView(factory={board},update={ it.showOriginal(previous) },
                            modifier=Modifier.fillMaxSize().onGloballyPositioned {
                                if(!previous)board.alignPaper(it.positionInWindow().y.roundToInt())
                            })
                        if(previous) {
                            val original=board.previous
                            if(original!=null)OriginalPaper(original,board.gesturesLocked)
                            if(original==null || original.draft.ink.isEmpty() && original.figure==null)
                                Text(if(original==null)"上题原稿暂不可用" else "上题没有手写笔迹",
                                    Modifier.align(Alignment.Center),color=muted,fontSize=14.sp)
                        }
                    }
                    if(!previous) {
                        if(study && !choicesInRail)AnswerDock(board)
                        HorizontalDivider(color=rule)
                        if(board.math.opened && board.options.bottom && board.capture==null)MathStrip(board)
                        if(board.selection.items.isNotEmpty())SelectedTools(board)
                        Footer(board,side && !split) { pane=if(reply==null) QuestionPane.PROMPT else QuestionPane.FEEDBACK }
                    }
                    Panels(board)
                    NoteDialogs(board)
                    board.correction?.let { CorrectionSheet(board,it) { pane=QuestionPane.PROMPT } }
                    StartGuide(board)
                }
                if(!overlay) StudyPanel(board)
                }
                if(!previous && board.options.bottom) Toolbar(board)
                }
                if(overlay && board.desk.side!=null) {
                    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.16f)).clickable { board.desk.side=null })
                    Surface(Modifier.align(Alignment.CenterEnd)) { StudyPanel(board) }
                }
                }
            }
        }
    }
    override fun onResume() {
        super.onResume()
        board.feedback.resume()
        runCatching { board.link.resume() }.onFailure { android.util.Log.w("PadUSB","USB unavailable",it) }
    }
    override fun onPause() {
        board.link.pause()
        board.pause()
        super.onPause()
    }
    override fun onDestroy() {
        board.link.close()
        super.onDestroy()
    }
}

@Composable
private fun ReviewControls(board:InkBoard,back:()->Unit) {
    val snapshot=board.previous
    val count=snapshot?.draft?.ink?.size ?: 0
    val busy=board.preparingCopy
    androidx.activity.compose.BackHandler(enabled=board.correction==null && board.draft==null &&
        board.desk.side==null && !busy,onBack=back)
    Row(Modifier.fillMaxWidth().background(paleBlue).padding(horizontal=12.dp,vertical=4.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Text(if(count==0)"上题原稿 · 只读" else "上题原稿 · 只读 · $count 笔",
            Modifier.weight(1f),color=navy,fontSize=15.sp,fontWeight=FontWeight.Medium,maxLines=2)
        TextButton(onClick=board::correctPrevious,enabled=snapshot!=null && !busy && !board.link.checking &&
            !board.link.handIns.waiting && board.canRequestSubmit && board.saveLabel=="已存本机") {
            Text(if(busy)"正在保存…" else "订正上题")
        }
        Button(onClick=back,enabled=!busy,shape=curve,contentPadding=PaddingValues(horizontal=14.dp)) {
            Text("返回本题")
        }
    }
}

@Composable
private fun QuestionStrip(board: InkBoard, pane: QuestionPane, rail:Boolean, select: (QuestionPane) -> Unit) {
    val link = board.link
    val feedback = link.feedback
    val quotes = link.quotes
    val reply = quotes.snapshot ?: feedback.current
    val shown = reply ?: feedback.previous
    val expanded = pane == QuestionPane.PROMPT
    val reading = pane == QuestionPane.FEEDBACK
    val focus = LocalFocusManager.current
    var waiting by remember(link.prompt) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val prior=reading && reply==null && shown!=null
    val typing=WindowInsets.ime.getBottom(LocalDensity.current)>0 && link.written.kind.isNotEmpty()
    Column(Modifier.fillMaxWidth().background(Color(0xfff6f8fc)).padding(horizontal=if(rail) 14.dp else 8.dp)) {
        Row(verticalAlignment=Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
                TextButton(onClick={select(if(expanded && !rail) QuestionPane.CLOSED else QuestionPane.PROMPT)}) {
                    Text("题干",color=if(expanded)navy else muted,fontWeight=if(expanded) FontWeight.Bold else FontWeight.Normal)
                }
                if(shown!=null) TextButton(enabled=reply!=null || reading ||
                    board.canRequestSubmit && !board.inkPending && !link.handIns.waiting,onClick={
                    focus.clearFocus(force=true)
                    if(reply==null) board.desk.side=null
                    select(if(reading) QuestionPane.PROMPT else QuestionPane.FEEDBACK)
                }) { Text(if(reply==null) "上题反馈" else "AI 反馈",color=if(reading)navy else muted,
                    fontWeight=if(reading)FontWeight.Bold else FontWeight.Normal) }
                if(!prior && link.hasFigure && reply?.next==null) TextButton(onClick=link::locateFigure){Text("题图")}
            }
            if(board.capture==null) reply?.next?.let { ticket ->
                Button(onClick={feedback.advance(ticket)},enabled=link.connected && feedback.request==null,
                    shape=curve,contentPadding=PaddingValues(horizontal=10.dp)) {Text(if(reply.practice)"再练一道" else "下一题")}
            }
            Box {
                Tool("本题操作",Glyph.MORE){menu=true}
                DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                    if(!prior && link.hasFigure) DropdownMenuItem(text={Text("定位题图")},onClick={menu=false;link.locateFigure()})
                    if(board.capture==null) {
                        DropdownMenuItem(text={Text(if(prior)"保存上一题与讲解" else "存为笔记")},
                            enabled=if(prior)board.previous!=null else board.saveLabel=="已存本机",
                            onClick={menu=false;if(prior)board.copyPrevious() else board.copyPaper()})
                        DropdownMenuItem(text={Text("查笔记")},onClick={menu=false;board.desk.open(Side.NOTES)})
                        if(!prior) DropdownMenuItem(text={Text("本题追问")},onClick={menu=false;board.desk.open(Side.HISTORY)})
                        if(!prior) DropdownMenuItem(text={Text("预览稿")},onClick={menu=false;board.desk.open(Side.PREVIEW)})
                    }
                    DropdownMenuItem(text={Text("退出联动")},onClick={menu=false;waiting=!link.leave()})
                }
            }
            Tool(if(pane==QuestionPane.CLOSED)"展开题目" else "收起阅读",Glyph.PANE) {
                select(if(prior || pane==QuestionPane.CLOSED) QuestionPane.PROMPT else QuestionPane.CLOSED)
            }
        }
        val notice=when{
            waiting -> "请抬笔并等保存完成后再退出"
            prior -> if(link.connected)"上题讲解 · 订正另存为笔记" else "连接中断 · 仍可在本机订正上题"
            !link.connected && link.answers.accepted -> link.submissionLabel+
                if(reply?.phase=="done") " · 电脑离线" else " · 重连后继续接收讲解"
            !link.connected && (link.handIns.waiting || link.checking) -> link.submissionLabel
            !link.connected && (link.handIns.refused || link.answers.notSent || link.written.notSent) ->
                "本次未提交 · 可继续写，重连后请重新提交"
            !link.connected -> "连接中断 · 继续写，重连后同步"
            feedback.request!=null -> "正在切题 · 请抬笔"
            link.answers.accepted && reply==null -> link.submissionLabel+" · 正在等待讲解"
            link.submissionLabel.isNotBlank() && reply==null -> link.submissionLabel
            reading && reply!=null -> listOf(link.submissionLabel,reply.label).filter(String::isNotBlank).joinToString(" · ")
            else -> ""
        }
        if(notice.isNotEmpty()) Text(notice,color=if(link.connected)navy else Color(0xff99520e),fontSize=13.sp)
        HorizontalDivider(color=rule)
        val limit=if(rail) 2400 else if(typing) 76 else 156
        if(pane!=QuestionPane.CLOSED) Box((if(rail)Modifier.weight(1f) else Modifier).fillMaxWidth().padding(vertical=8.dp)){
            // Preserve the live prompt DOM (including horizontal KaTeX scroll)
            // only for this question, even while reading a different explanation.
            key(board.pageId,link.prompt) {
                QuestionMarkdown(link.prompt,limit,quotes,reply,visible=expanded)
            }
            if(!expanded && shown!=null) key(shown.id){
                if(shown.text.isNotBlank()) QuestionMarkdown(shown.text,limit,reply?.let{quotes},reply,"feedback")
                else Text(when(shown.phase){"done"->"这次没有文字讲解。";"error"->"请在电脑检查回复。";else->"等待讲解…"},color=muted)
            }
        }
        if(board.capture==null && !typing && reading && (reply?.phase=="done" || reply?.phase=="error")) {
            TextButton(enabled=board.canRequestSubmit && board.saveLabel=="已存本机",onClick=board::copyPaper) {
                Text("保存本题")
            }
        }
        if(!prior && board.capture==null && !typing) QuoteBar(link,expanded||reading && reply!=null,board::beginCapture)
    }
}

private enum class Glyph(val path: String) {
    MORE("M4 12h1M11.5 12h1M19 12h1"),
    PANE("M3 4h18v16H3ZM10 4v16"),
    LOCK("M5 10h14v11H5ZM8 10V7a4 4 0 0 1 8 0v3M12 14v3"),
    OPEN("M5 10h14v11H5ZM8 10V7a4 4 0 0 1 8 0M12 14v3"),
    BOOK("M6 3h14v18H6q-3 0-3-3V6q0-3 3-3ZM3 18q0-3 3-3h14M8 3v12M12 7h5M12 10h3"),
    ASK("M9 8a3 3 0 1 1 4.5 2.6Q12 11.5 12 13M12 16v.2M21 11a9 9 0 1 0-15 6.7L5 22l5-2.3A9 9 0 0 0 21 11Z"),
    MATH("M3 20L20 3V20ZM10 17H17V10ZM6 16l2 2M10 12l2 2M14 8l2 2"),
    ADD("M12 5v14M5 12h14"),
    PREFS("M3 6h4M11 6h10M3 12h10M17 12h4M3 18h5M12 18h9M7 4h4v4H7ZM13 10h4v4h-4ZM8 16h4v4H8Z"),
    LASSO("M7 17C-2 14 2 4 12 4C23 4 26 15 13 17M8 16a2 2 0 1 0 4 0a2 2 0 1 0-4 0M10 18q1 5 8 2"),
    MONO("M4 20l1-5L17 3q1-1 2 0l2 2q1 1 0 2L9 19Z M14 6l4 4M5 15l4 4"),
    INK("M3 21l4-12 8-4 4 4-4 8Z M14 4l2-2 6 6-2 2M3 21l7-7M10 12a1.5 1.5 0 1 0 3 0a1.5 1.5 0 1 0-3 0"),
    MARK("M3 16l4-4 5 5-4 4ZM7 12l9-10 6 6-10 9M13 21h8"),
    ERASER("M3 14l11-11 8 8-10 10H9ZM8 9l8 8M12 21h9"),
    UNDO("M8 5L2 11l6 6M3 11h10q8 0 8 8"),
    REDO("M16 5l6 6-6 6M21 11H11q-8 0-8 8"),
    PAPER("M5 3h14v18H5ZM8 8h8M8 12h8M8 16h5"),
    CLEAR("M3 6h18M9 6V3h6v3M6 6l1 15h10l1-15M10 10v7M14 10v7"),
    RESET("M3 9V3h6M15 3h6v6M21 15v6h-6M9 21H3v-6M9 12h6M12 9v6"),
    WAVE("M2 13h4l3-9 5 16 3-10 2 3h3")
}

@Composable
private fun IconLine(symbol: Glyph, tint: Color) {
    val path = remember(symbol) { PathParser().parsePathString(symbol.path).toPath() }
    Canvas(Modifier.size(22.dp)) {
        scale(size.width / 24, pivot = Offset.Zero) {
            drawPath(path, tint, style = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

@Composable
private fun Tool(name: String, icon: Glyph, active: Boolean = false, enabled: Boolean = true,
                 label: Boolean = false, click: () -> Unit) {
    val tint = if (!enabled) Color(0xffc5d0df) else if (active) navy else ink
    Row(Modifier.height(48.dp).widthIn(min = 48.dp).clip(curve)
        .background(if (active) paleBlue else Color.Transparent)
        .semantics { contentDescription = name; selected = active }
        .clickable(enabled = enabled, onClick = click).padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        IconLine(icon, tint)
        if (label) Text(name, Modifier.padding(start = 6.dp), color = tint, fontSize = 14.sp,
            fontWeight = if (active) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
    }
}

// The editor owns an independent note paper. It never replaces the linked
// question's board, opens a transport or contributes strokes to a submission.
@Composable private fun CorrectionSheet(owner:InkBoard,sheet:InkBoard,returnToQuestion:()->Unit) {
    var explain by remember(sheet) { mutableStateOf(false) }
    val finished=sheet.saveLabel=="已存本机" && sheet.canSubmit()
    val canClose=finished || sheet.status.startsWith("读取失败")
    fun close() {
        if(canClose) {
            sheet.saveCamera()
            owner.correction=null
            if(owner.link.prompt.isNotBlank())returnToQuestion()
        }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest=::close,
        properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)) {
        Column(Modifier.fillMaxSize().background(Color.White).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().background(paleBlue).padding(horizontal=12.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Text("上题订正副本 · "+sheet.saveLabel,Modifier.weight(1f),color=navy,maxLines=2)
                if(sheet.status.contains("保存失败"))TextButton(onClick=sheet::retrySave) {Text("重试保存")}
                Button(onClick=::close,enabled=canClose,shape=curve){
                    Text(if(owner.link.prompt.isBlank())"返回画布" else "返回本题")
                }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=8.dp),
                verticalAlignment=Alignment.CenterVertically) {
                Tool("撤销",Glyph.UNDO,enabled=sheet.canUndo,click=sheet::undo)
                Tool("恢复",Glyph.REDO,enabled=sheet.canRedo,click=sheet::redo)
                Tool("笔",Glyph.valueOf(sheet.pens.current.type.name),sheet.pens.mode==Mode.WRITE){sheet.tool(Mode.WRITE)}
                Tool("橡皮",Glyph.ERASER,sheet.pens.mode==Mode.ERASE){sheet.tool(Mode.ERASE)}
                Tool(if(sheet.gesturesLocked)"解锁手势" else "锁定手势",if(sheet.gesturesLocked)Glyph.LOCK else Glyph.OPEN,
                    active=sheet.gesturesLocked,click=sheet::toggleGestureLock)
                if(!sheet.source?.feedback.isNullOrBlank()) TextButton(onClick={explain=!explain}) {
                    Text(if(explain)"收起讲解" else "查看讲解")
                }
                if(sheet.figure!=null)TextButton(onClick=sheet::locateFigure){Text("定位题图")}
                Text("批注只保存在笔记中",fontSize=13.sp,color=muted)
            }
            if(explain)sheet.source?.let { Box(Modifier.padding(horizontal=16.dp,vertical=6.dp)) { QuestionMarkdown(it.feedback,190) } }
            HorizontalDivider(color=rule)
            if(sheet.currentNote?.trash==true)Text("这份副本已移入回收站，请恢复后继续。")
            else AndroidView(factory={sheet},modifier=Modifier.fillMaxWidth().weight(1f))
        }
    }
}

@Composable
private fun Separator() = Box(Modifier.padding(horizontal = 7.dp).size(1.dp, 24.dp).background(rule))

@Composable
private fun Toolbar(b: InkBoard) {
    b.capture?.let { RegionToolbar(it,b.link,b::endCapture); return }
    val pens = b.pens
    var overflow by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().padding(horizontal=6.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically) {
        BoxWithConstraints(Modifier.weight(1f)) {
            val wide = maxWidth >= 815.dp
            val showWidth = maxWidth >= 640.dp
            val itemWidth = 48.dp
            val step = with(LocalDensity.current) { itemWidth.toPx() }
            var dragging by remember { mutableIntStateOf(-1) }
            var offset by remember { mutableFloatStateOf(0f) }
            val scroll = rememberScrollState()
            Row(Modifier.horizontalScroll(scroll),
                verticalAlignment = Alignment.CenterVertically) {
                Tool("撤销", Glyph.UNDO, enabled = b.canUndo, click = b::undo)
                Tool("恢复", Glyph.REDO, enabled = b.canRedo, click = b::redo)
                Tool("橡皮",Glyph.ERASER,pens.mode==Mode.ERASE) {
                    if(pens.mode==Mode.ERASE) b.panel=Panel.ERASER else b.tool(Mode.ERASE)
                }
                Tool("套索",Glyph.LASSO,pens.mode==Mode.LASSO) {
                    if(pens.mode==Mode.LASSO) b.panel=Panel.SELECT else b.tool(Mode.LASSO)
                }
                Separator()
                pens.pens.forEachIndexed { i, pen ->
                    val active = pens.index == i && pens.mode == Mode.WRITE
                    val moving = dragging == i
                    Column(Modifier.width(itemWidth).height(48.dp).zIndex(if (moving) 1f else 0f)
                        .offset { IntOffset(if (moving) offset.roundToInt() else 0, 0) }
                        .clip(curve).background(if (moving) Color(0xffcce4ff) else if (active) paleBlue else Color.White)
                        .semantics { contentDescription = "第${i+1}支${pen.type.label}"; selected = active }
                        .pointerInput(pens.pens, i, step) {
                            detectDragGesturesAfterLongPress(
                                onDragStart = { dragging = i; offset = 0f },
                                onDragEnd = {
                                    pens.move(i, (i+(offset/step).roundToInt()).coerceIn(pens.pens.indices))
                                    dragging = -1; offset = 0f
                                },
                                onDragCancel = { dragging = -1; offset = 0f },
                                onDrag = { change, amount -> change.consume(); offset += amount.x })
                        }
                        .clickable { if (active) b.panel = Panel.PEN else b.selectPen(i) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center) {
                        IconLine(Glyph.valueOf(pen.type.name), if (pen.type == Pen.MARK) ink else Color(pen.rgb))
                        Spacer(Modifier.height(5.dp))
                        Box(Modifier.width(27.dp).height((pen.width+2f).coerceIn(3f,8f).dp)
                            .background(Color(pen.rgb), CircleShape))
                    }
                }
                if(wide) Tool("新增笔",Glyph.ADD){ b.panel=Panel.ADD }
                if (showWidth) Text(pens.current.type.label+"  "+pens.current.width,Modifier.padding(horizontal=8.dp),color=muted,fontSize=13.sp)
                Separator()
                Tool("数学",Glyph.MATH,active=b.math.opened,label=wide,click=b::toggleMath)
                if(wide) Tool("纸张",Glyph.PAPER,active=b.paper!=Paper.PLAIN){ b.panel=Panel.PAPER }
            }
        }
        Tool(if(b.gesturesLocked)"解锁手势" else "锁定手势",if(b.gesturesLocked)Glyph.LOCK else Glyph.OPEN,
            active=b.gesturesLocked,click=b::toggleGestureLock)
        Tool("笔记",Glyph.BOOK,active=b.currentNote!=null){b.libraryOpen=true}
        Box {
            Tool("更多工具",Glyph.MORE){overflow=true}
            DropdownMenu(expanded=overflow,onDismissRequest={overflow=false}){
                fun open(panel:Panel){overflow=false;b.panel=panel}
                DropdownMenuItem(text={Text("调整常用笔")},onClick={open(Panel.PEN)})
                DropdownMenuItem(text={Text("新增笔")},onClick={open(Panel.ADD)})
                DropdownMenuItem(text={Text("数学工具")},onClick={overflow=false;b.toggleMath()})
                DropdownMenuItem(text={Text("纸张 · "+b.paper.label)},onClick={open(Panel.PAPER)})
                DropdownMenuItem(text={Text("偏好设置")},onClick={open(Panel.SETTINGS)})
                DropdownMenuItem(text={Text(if(b.showStats)"关闭笔检测" else "笔检测")},onClick={overflow=false;b.showStats=!b.showStats})
                HorizontalDivider()
                DropdownMenuItem(text={Text("清空画布",color=MaterialTheme.colorScheme.error)},enabled=b.count>0,onClick={open(Panel.CLEAR)})
            }
        }
    }
}

@Composable
private fun MathStrip(b: InkBoard) {
    val m = b.math
    val chosen = m.figure
    val scroll = rememberScrollState()
    Column(Modifier.fillMaxWidth().background(Color(0xffeff3fa))) {
        Row(Modifier.fillMaxWidth().horizontalScroll(scroll).padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Figure.entries.forEach { f ->
                val active = f == chosen
                Box(Modifier.height(42.dp).widthIn(min = 56.dp).clip(curve)
                    .background(if (active) navy else Color.Transparent)
                    .semantics { selected = active }
                    .clickable { b.mathTool(f) }.padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
                    Text(f.label, color = if (active) Color.White else ink, fontSize = 14.sp,
                        fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
                }
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            val fit = m.fit
            Text(when {
                fit != null -> "松笔生成${fit.figure.label}，撤销可还原手绘"
                chosen == Figure.FREE && !m.recognizeHold -> "自由书写"
                else -> chosen.hint
            }, color = muted, fontSize = 13.sp)
            Spacer(Modifier.width(16.dp))
            if (chosen == Figure.FREE) {
                FilterChip(m.recognizeHold,onClick = m::toggleHold,
                    label = { Text(if (m.recognizeHold) "停笔识别已开" else "停笔识别已关") })
            }
            when (chosen) {
                Figure.LENS -> {
                    Choices(listOf("2×","3×","4×"),m.magnification-2, scrollable = false) { m.zoom(it+2) }
                    TextButton(onClick = m::recenter) { Text("居中") }
                }
                Figure.AXES -> {
                    Text("刻度间距", color = ink, fontSize = 13.sp)
                    Spacer(Modifier.width(8.dp))
                    val steps = listOf(10,20,30,40,60)
                    Choices(steps.map { it.toString() }, steps.indexOf(m.spacing), scrollable = false) { m.ticks(steps[it]) }
                }
                Figure.RULER,Figure.FREE,Figure.LINE,Figure.DASH,Figure.ARROW -> {
                    Spacer(Modifier.width(8.dp))
                    FilterChip(m.snap,onClick = m::toggleSnap,
                        label = { Text(if (m.snap) "15° 吸附已开" else "15° 吸附已关") })
                    if (chosen == Figure.RULER) TextButton(onClick = m::recenter) { Text("重置直尺") }
                }
                else -> Unit
            }
            TextButton(onClick = b::toggleMath) { Text("收起") }
        }
    }
}

@Composable
private fun SelectedTools(b: InkBoard) {
    val sel = b.selection
    Row(Modifier.fillMaxWidth().background(Color(0xffeff3fa)).horizontalScroll(rememberScrollState())
        .padding(horizontal = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("已选 ${sel.items.size} 笔", color = navy, fontSize = 13.sp, fontWeight = FontWeight.Bold)
        if (b.link.prompt.isNotEmpty()) {
            for (role in StepRole.entries) {
                val marked=sel.items.values.all { it.role==role }
                TextButton(onClick={ b.applySelection { classify(role) } },enabled=!marked) {
                    Text((if (marked) "✓ " else "标为") + role.label)
                }
            }
        }
        TextButton(onClick = { sel.copy() }) { Text("复制") }
        TextButton(onClick = { sel.copy(); b.applySelection { delete() } }) { Text("剪切") }
        TextButton(onClick = b::paste, enabled = sel.clipboard.isNotEmpty()) { Text("粘贴") }
        TextButton(onClick = { b.applySelection { transform(scale = 1.1f) } }) { Text("放大") }
        TextButton(onClick = { b.applySelection { transform(scale = 1f/1.1f) } }) { Text("缩小") }
        TextButton(onClick = { b.applySelection { transform(angle = .2617994f) } }) { Text("旋转") }
        TextButton(onClick = { b.applySelection { transform(width = 1.25f) } }) { Text("加粗") }
        TextButton(onClick = { b.applySelection { transform(width = .8f) } }) { Text("变细") }
        Palette(inks.take(4), null) { b.applySelection { transform(rgb = it) } }
        TextButton(onClick = { b.applySelection { delete() } }) { Text("删除", color = Color(0xffae352a)) }
        TextButton(onClick = { b.tool(Mode.WRITE) }) { Text("完成") }
    }
}

private val inks = listOf(0xff17212b, 0xff245db8, 0xffd04440, 0xff12745b, 0xff864dc5, 0xffd48416, 0xff73828a)
private val markers = listOf(0xffffcf32, 0xff82e6a7, 0xff60dbe7, 0xffff8caa, 0xffffa559, 0xffbc9df4, 0xff8bb5ff)

@Composable
private fun Palette(colors: List<Long>, current: Int?, choose: (Int) -> Unit) {
    // The selection strip already scrolls horizontally. Avoid an unbounded nested scroller.
    Row(if (current == null) Modifier else Modifier.horizontalScroll(rememberScrollState())) {
        colors.forEachIndexed { i, color ->
            val chosen = color.toInt() == current
            Box(Modifier.size(42.dp).clip(CircleShape).clickable { choose(color.toInt()) }
                .semantics { contentDescription = "颜色 ${i+1}"; selected = chosen }
                .border(2.dp, if (chosen) navy else Color.Transparent, CircleShape)
                .padding(7.dp).background(Color(color), CircleShape))
        }
    }
}

@Composable
private fun Choices(labels: List<String>, selected: Int, scrollable: Boolean = true, choose: (Int) -> Unit) {
    val modifier = if (scrollable) Modifier.horizontalScroll(rememberScrollState()) else Modifier
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        labels.forEachIndexed { i, name ->
            FilterChip(selected == i, onClick = { choose(i) }, label = { Text(name) },
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = paleBlue, selectedLabelColor = navy))
        }
    }
}

@Composable
private fun Check(title: String, active: Boolean, change: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 46.dp).clickable { change(!active) },
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), color = ink, fontSize = 15.sp)
        Switch(checked = active, onCheckedChange = change)
    }
}

@Composable
private fun Adjust(label: String, value: Float, range: ClosedFloatingPointRange<Float> = 0f..1f,
                   change: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.width(76.dp), fontSize = 14.sp)
        Slider(value = value.coerceIn(range), modifier = Modifier.weight(1f), valueRange = range,
            onValueChange = { change(if (range.endInclusive > 1f) (it*10).roundToInt()/10f else it) })
        Text(if (range.endInclusive > 1f) " $value" else " ${(value*100).roundToInt()}%",
            Modifier.width(57.dp), textAlign = androidx.compose.ui.text.style.TextAlign.End,
            fontSize = 14.sp, color = muted)
    }
}

@Composable
private fun BrushOptions(b: InkBoard, add: Boolean) {
    val pens = b.pens
    var p by remember { mutableStateOf(if (add) Favorite.initial.first() else pens.current) }
    val context = LocalContext.current
    val sample = remember { InkBoard(context, true, b) }
    var deleting by remember { mutableStateOf(false) }
    val types = listOf(Pen.MONO, Pen.INK, Pen.MARK)
    Choices(types.map { it.label }, types.indexOf(p.type)) { p = Favorite.initial.first { f -> f.type == types[it] } }
    val styles = remember { listOf(
        "数学" to Favorite.initial[0],
        "中文" to Favorite.initial[1].copy(smooth = .22f),
        "速记" to Favorite(Pen.MONO, 0xff243142.toInt(), 2.1f),
        "工整" to Favorite.initial[1].copy(smooth = .56f, speed = .04f),
        "几何" to Favorite.initial[3].copy(width = 1.1f),
        "铅灰" to Favorite(Pen.INK, 0xff464a50.toInt(), 2f, .76f, .15f, .96f, .55f)
    ) }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        styles.forEach { (name, preset) ->
            TextButton(onClick = { p = preset }) { Text(name) }
        }
    }
    Box(Modifier.fillMaxWidth().height(112.dp).clip(curve).border(1.dp, rule, curve)) {
        AndroidView(factory = { sample }, update = { it.sample = p }, modifier = Modifier.fillMaxSize())
        if (sample.count == 0) Text("在这里试写，笔迹不保存", Modifier.align(Alignment.TopStart).padding(10.dp),
            fontSize = 12.sp, color = muted)
        else TextButton(onClick = sample::clear, modifier = Modifier.align(Alignment.TopEnd)) { Text("重试") }
    }
    Spacer(Modifier.height(8.dp))
    Palette(if (p.type == Pen.MARK) markers else inks, p.rgb) { p = p.copy(rgb = it) }
    Adjust("粗细", p.width, if (p.type == Pen.MARK) 4f..32f else .5f..7f) { p = p.copy(width = it) }
    Adjust("透明度", 1f-p.opacity, 0f..0.9f) { p = p.copy(opacity = 1f-it) }
    Adjust("平滑度", p.smooth) { p = p.copy(smooth = it) }
    if (p.type == Pen.INK) {
        Adjust("压感", p.strength) { p = p.copy(strength = it) }
        Adjust("起收笔", p.edge) { p = p.copy(edge = it) }
        Adjust("快写变细", p.speed) { p = p.copy(speed = it) }
        val curves = listOf(.55f, 1f, 1.75f)
        Choices(listOf("轻压敏感", "标准", "重压敏感"), curves.indexOf(p.curve)) { p = p.copy(curve = curves[it]) }
    }
    HorizontalDivider(color = rule)
    Row(Modifier.fillMaxWidth().padding(top = 8.dp).horizontalScroll(rememberScrollState()),
        verticalAlignment = Alignment.CenterVertically) {
        Button(onClick = { b.deselect(); if (add) pens.add(p) else pens.update(p); b.panel = null }) {
            Text(if (add) "添加" else "保存")
        }
        TextButton(onClick = { p = Favorite.initial.first { it.type == p.type } }) { Text("重置") }
        if (!add) {
            TextButton(onClick = { b.deselect(); pens.add(p); b.panel = null }) { Text("另存一支") }
            if (pens.pens.size > 1) TextButton(onClick = {
                if (deleting) { b.deselect(); pens.delete(); b.panel = null } else deleting = true
            }) { Text(if (deleting) "确认删除" else "删除", color = Color(0xffae352a)) }
        }
    }
}

@Composable
private fun FeedbackSettings(b: InkBoard) {
    val f = b.feedback
    val context = LocalContext.current
    val sample = remember { InkBoard(context,true,b) }
    Text("手写笔反馈", color = navy, fontWeight = FontWeight.Bold, fontSize = 16.sp)
    Text(f.status, Modifier.padding(top = 6.dp), color = muted, fontSize = 13.sp)
    if (f.available) {
        Check("笔身振动",f.hapticsOn,f::haptics)
        if (f.hapticsOn) Adjust("振感强度",f.strength,change = f::strength)
    }
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        if (f.available) TextButton(enabled = f.hapticsOn && f.strength > 0, onClick = f::test) { Text("试振") }
        if (f.hasSettings) TextButton(onClick = f::openSettings) { Text("系统手写笔触感") }
        TextButton(onClick = f::refresh) { Text("重新检测") }
    }
    Check("纸笔摩擦声",f.soundOn,f::sound)
    if (f.soundOn) {
        Adjust("声音大小",f.volume,change = f::volume)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("随笔速和压力变化，使用媒体音量", Modifier.weight(1f), color = muted, fontSize = 13.sp)
            TextButton(enabled = f.volume > 0, onClick = f::listen) { Text("试听") }
        }
    }
    if (f.message.isNotEmpty()) Text(f.message, color = muted, fontSize = 13.sp)
    Box(Modifier.fillMaxWidth().height(116.dp).clip(curve).border(1.dp, rule, curve)) {
        AndroidView(factory = { sample }, update = { it.sample = b.pens.current }, modifier = Modifier.fillMaxSize())
        if (sample.count == 0) Text("在这里试写，不保存到草稿", Modifier.align(Alignment.TopStart).padding(10.dp),
            fontSize = 12.sp, color = muted)
        else TextButton(onClick = sample::clear, modifier = Modifier.align(Alignment.TopEnd)) { Text("重试") }
    }
    HorizontalDivider(Modifier.padding(vertical = 14.dp),color = rule)
}

@Composable
private fun Panels(b: InkBoard) {
    val panel = b.panel ?: return
    val o = b.options
    if (panel == Panel.CLEAR) {
        AlertDialog(onDismissRequest = { b.panel = null },
            title = { Text("清空这张草稿？") },
            text = { Text("将清除全部 ${b.count} 笔，包括屏幕外的笔迹。本次使用中可以撤销。") },
            confirmButton = { TextButton(onClick = { b.clear(); b.panel = null }) { Text("清空", color = Color(0xffae352a)) } },
            dismissButton = { TextButton(onClick = { b.panel = null }) { Text("取消") } })
        return
    }
    Dialog(onDismissRequest = { b.panel = null }) {
        Surface(shape = RoundedCornerShape(24.dp), color = Color.White) {
            Column(Modifier.width(440.dp).padding(horizontal = 22.dp, vertical = 14.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(when (panel) {
                        Panel.PEN -> "调整常用笔"
                        Panel.ADD -> "新建常用笔"
                        Panel.ERASER -> "橡皮擦"
                        Panel.SELECT -> "套索选择"
                        Panel.PAPER -> "纸张"
                        Panel.SETTINGS -> "书写与手势"
                        else -> "快捷工具"
                    }, Modifier.weight(1f), fontWeight = FontWeight.Bold, fontSize = 19.sp)
                    TextButton(onClick = { b.panel = null }) {
                        Text(if (panel == Panel.PEN || panel == Panel.ADD) "取消" else "完成")
                    }
                }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    when(panel) {
                        Panel.ADD, Panel.PEN -> BrushOptions(b, panel == Panel.ADD)
                        Panel.ERASER -> {
                            Choices(listOf("整笔擦除","局部擦除"), if (o.partial) 1 else 0) { b.configure(o.copy(partial = it == 1)) }
                            Adjust("直径",o.diameter,6f..48f) { b.configure(o.copy(diameter = it)) }
                            Text("允许擦除", fontSize = 14.sp, color = muted)
                            Choices(Filter.entries.map { it.label },o.filter.ordinal) { b.configure(o.copy(filter = Filter.entries[it])) }
                            Check("擦一次后自动切回笔",o.once) { b.configure(o.copy(once = it)) }
                        }
                        Panel.SELECT -> {
                            Choices(listOf("自由套索","矩形框选"),if (o.rectangle) 1 else 0) { b.configure(o.copy(rectangle = it == 1)) }
                            Check("仅选取完全圈入的笔迹",o.fit) { b.configure(o.copy(fit = it)) }
                            Text("圈选后用笔拖动选区，点空白处取消选择。", fontSize = 14.sp, color = muted)
                            TextButton(enabled = b.selection.clipboard.isNotEmpty(), onClick = { b.paste(); b.panel = null }) { Text("粘贴到视野中心") }
                        }
                        Panel.PAPER -> Choices(Paper.entries.map { it.label },b.paper.ordinal) {
                            b.setPage(Paper.entries[it]); b.panel = null
                        }
                        Panel.SETTINGS -> {
                            val relay = b.link.wireless
                            var connections by remember { mutableStateOf(false) }
                            TextButton(onClick={connections=!connections}) { Text(if(connections)"收起连接设置" else "连接与配对  ›") }
                            if(connections) {
                            PairControls(relay)
                            if (relay.paired) {
                                var confirm by remember { mutableStateOf(false) }
                                Check("启用无线连接",
                                    relay.enabled, relay::toggle)
                                Row {
                                    TextButton(onClick = { if (confirm) relay.forget() else confirm = true }) {
                                        Text(if (confirm) "确认解除，需重新配对" else "解除无线配对")
                                    }
                                    if (confirm) TextButton(onClick = { confirm = false }) { Text("取消") }
                                }
                                HorizontalDivider(color = rule)
                            }
                            }
                            FeedbackSettings(b)
                            Text("再点当前笔调节参数，长按拖动可排序。", color = muted, fontSize = 13.sp)
                            Check("等宽笔轻防抖",o.steady) { b.configure(o.copy(steady = it)) }
                            Check("预测笔迹预览",o.predict) { b.configure(o.copy(predict = it)) }
                            Text("慢写时轻微稳线，快写与转折减弱。关闭轻防抖并将笔的平滑度设为 0，可保留原始轨迹。预测只影响落笔预览。",
                                color = muted, fontSize = 13.sp)
                            Check("停笔半秒识别直线与图形",b.math.recognizeHold) { b.math.toggleHold() }
                            Check("工具栏放在底部",o.bottom) { b.configure(o.copy(bottom = it)) }
                            Check("双指轻点撤销",o.undo) { b.configure(o.copy(undo = it)) }
                            Check("三指轻点恢复",o.redo) { b.configure(o.copy(redo = it)) }
                            Check("单指长按唤出快捷工具",o.quick) { b.configure(o.copy(quick = it)) }
                            Check("来回涂抹删除普通笔迹",o.scribble) { b.configure(o.copy(scribble = it)) }
                            HorizontalDivider(color = rule)
                            Text("按住笔键落笔", Modifier.padding(top = 14.dp), color = navy)
                            Choices(PenButton.entries.map { it.label },o.key.ordinal) { b.configure(o.copy(key = PenButton.entries[it])) }
                            Check("双击笔键切换上一支笔",o.doubleKey) { b.configure(o.copy(doubleKey = it)) }
                            Text("点工具栏的锁可停用画布手势，手写笔仍可用。三指轻点无响应时，点工具栏的恢复箭头。", color = muted, fontSize = 13.sp)
                        }
                        Panel.QUICK -> {
                            Row {
                                TextButton(onClick = { b.tool(Mode.WRITE); b.panel = null }) { Text("写字") }
                                TextButton(onClick = { b.tool(Mode.ERASE); b.panel = null }) { Text("橡皮") }
                                TextButton(onClick = { b.tool(Mode.LASSO); b.panel = null }) { Text("套索") }
                                TextButton(enabled = b.selection.clipboard.isNotEmpty(), onClick = { b.paste(); b.panel = null }) { Text("粘贴") }
                            }
                        }
                        else -> Unit
                    }
                }
            }
        }
    }
}

@Composable
private fun Footer(b: InkBoard, reopen:Boolean, open:()->Unit) {
    if (b.showStats) {
        Column(Modifier.fillMaxWidth().background(Color(0xfff6f8fc)).padding(horizontal = 20.dp, vertical = 10.dp)) {
            Text("${android.os.Build.MODEL}  ·  Android ${android.os.Build.VERSION.RELEASE}    /    ${b.stats}",
                fontSize = 14.sp, color = navy, fontWeight = FontWeight.Medium)
            Text("压力峰值按每笔记录。倾角或按键为 0 时，可能是设备未上报。", color = muted, fontSize = 12.sp)
        }
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal=8.dp)) {
        val narrow=maxWidth<510.dp
        val wide=maxWidth>=660.dp
        val study=b.link.prompt.isNotEmpty()
        var roleMenu by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically) {
            if(reopen) Tool("展开题目",Glyph.PANE,label=wide,click=open)
            if(study) Box {
                TextButton(onClick={roleMenu=true}){Text(b.writingRole.label+" ▾")}
                DropdownMenu(expanded=roleMenu,onDismissRequest={roleMenu=false}){
                    for(role in listOf(StepRole.DRAFT,StepRole.FINAL)){
                        DropdownMenuItem(text={Text(role.label+" · "+if(role==StepRole.DRAFT)b.roles.draft else b.roles.final)},
                            onClick={b.writeAs(role);roleMenu=false})
                    }
                    DropdownMenuItem(text={Text("作废 · "+b.roles.discarded+"　套索改标")},enabled=false,onClick={})
                }
            } else TextButton(onClick={b.desk.help=true}) { Text("连接电脑") }
            SaveIndicator(b,narrow)
            Spacer(Modifier.weight(1f))
            if(!narrow) Text(when {
                b.capture!=null -> "临时圈选"
                b.math.fit!=null -> "松笔生成"+b.math.fit?.figure?.label
                b.selection.items.isNotEmpty() -> "拖动选区"
                b.math.figure!=Figure.FREE && b.pens.mode==Mode.WRITE -> b.math.figure.label
                b.pens.mode==Mode.ERASE -> if(b.options.partial)"局部擦除" else "整笔擦除"
                b.pens.mode==Mode.LASSO -> if(b.options.rectangle)"矩形框选" else "自由套索"
                else -> ""
            },Modifier.padding(8.dp),fontSize=13.sp,color=muted,maxLines=1)
            Spacer(Modifier.weight(1f))
            Tool("圈选追问",Glyph.ASK,label=wide,enabled=b.capture==null,click=b::beginCapture)
            Row(Modifier.height(48.dp).clip(curve).clickable{b.resetCamera()}
                .semantics{contentDescription="回到原点"}.padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
                if(wide) IconLine(Glyph.RESET,muted)
                Text(" ${(b.camera.scale*100).roundToInt()}%",fontSize=13.sp,color=muted)
            }
        }
    }
}

@Composable private fun SaveIndicator(b:InkBoard,narrow:Boolean){
    val failed=b.status.contains("失败")
    val study=b.link.prompt.isNotEmpty()
    val text=when{
        failed -> b.status
        b.inkPending || b.status!="已存本机" -> "保存中"
        study && !b.link.connected -> "本机已存 · 离线"
        study && b.count==0 -> "已连接 · "+b.link.wireless.access.label.substringAfter(" · ")
        study && b.link.acknowledged==b.stamp -> "电脑已收稿"
        study -> "本机已存"
        else -> "已存本机"
    }
    val color=if(failed || study && !b.link.connected)Color(0xff9e473c) else muted
    Row(Modifier.height(48.dp).clickable{b.desk.open(Side.STATUS)}.padding(horizontal=10.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Box(Modifier.size(7.dp).background(if(text=="电脑已收稿")navy else color,CircleShape))
        Text("  "+text+if(narrow || b.count==0)"" else " · ${b.count} 笔",color=color,fontSize=13.sp,maxLines=1)
    }
}

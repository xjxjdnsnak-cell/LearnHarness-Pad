package local.learnharness.pad

import android.os.Bundle
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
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
import local.learnharness.pad.PaperStyle.navy
import local.learnharness.pad.PaperStyle.ink
import local.learnharness.pad.PaperStyle.paleBlue
import local.learnharness.pad.PaperStyle.muted
import local.learnharness.pad.PaperStyle.rule
import local.learnharness.pad.PaperStyle.pageWhite
import local.learnharness.pad.PaperStyle.exam
import local.learnharness.pad.PaperStyle.curve

internal object PaperStyle {
    val navy = Color(0xff224881)
    val ink = Color(0xff212633)
    val paleBlue = Color(0xffe8effa)
    val muted = Color(0xff626c7e)
    val rule = Color(0xffdeded8)
    val pageWhite = Color(0xfffffefb)
    val exam = Color(0xfffbfaf6)
    val curve = RoundedCornerShape(8.dp)
}

class MainActivity : ComponentActivity() {
    private lateinit var board: InkBoard
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        board = InkBoard(this)
        setContent {
            MaterialTheme(colorScheme = lightColorScheme(primary = navy, surface = pageWhite, onSurface = ink,
                secondaryContainer = paleBlue, onSecondaryContainer = navy, surfaceContainerHigh = Color.White,
                surfaceContainer = Color(0xfff6f8fc), outline = Color(0xff8290a7), outlineVariant = rule,
                onSurfaceVariant = muted, error = Color(0xff9e473c)),
                shapes = Shapes(small=RoundedCornerShape(8.dp),medium=curve,large=RoundedCornerShape(16.dp),extraLarge=RoundedCornerShape(18.dp)),
                typography = Typography(bodyLarge=androidx.compose.ui.text.TextStyle(fontSize=16.sp,lineHeight=25.sp),
                    bodyMedium=androidx.compose.ui.text.TextStyle(fontSize=14.sp,lineHeight=22.sp))) {
                StudyWorkspace(board)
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
private fun StudyWorkspace(board:InkBoard) {
    val cfg=androidx.compose.ui.platform.LocalConfiguration.current
    val overlay=cfg.screenWidthDp<740 || cfg.screenHeightDp>cfg.screenWidthDp
    Box(Modifier.fillMaxSize().background(pageWhite).safeDrawingPadding().imePadding()) {
        Column(Modifier.fillMaxSize()) {
            val link=board.link
            val reply=link.quotes.snapshot ?: link.feedback.current
            var pane by remember(board.pageId,link.prompt,reply?.id) {
                mutableStateOf(if(reply==null) QuestionPane.PROMPT else QuestionPane.FEEDBACK)
            }
            val previous=pane==QuestionPane.FEEDBACK && reply==null && link.feedback.previous!=null
            val study=link.prompt.isNotEmpty()
            val side=study && !overlay && board.desk.side==null
            val split=side && pane!=QuestionPane.CLOSED
            val tall=study && cfg.screenWidthDp>=540 && cfg.screenHeightDp>cfg.screenWidthDp && cfg.screenHeightDp>=800
            val portraitReading=tall && pane==QuestionPane.FEEDBACK && reply!=null
            val quoting=tall && !previous && (board.capture!=null || link.quotes.items.isNotEmpty())
            // The open composer is one selection tool across text and paper.
            // Never draw the learner's second circle into a submitted draft.
            if(study && !previous && link.supportsMixed && board.capture==null &&
                link.quotes.items.isNotEmpty() && !link.quotes.preview && !link.quotes.chat.busy &&
                !board.inkPending) {
                LaunchedEffect(board.pageId) { board.beginCapture() }
            }
            val ime=WindowInsets.ime.getBottom(LocalDensity.current)>0
            val paper=link.printed
            var plain by remember(board.pageId,link.prompt) {
                mutableStateOf(android.webkit.WebView.getCurrentWebViewPackage()==null)
            }
            val fullRows=!plain && (split || tall) && pane!=QuestionPane.CLOSED &&
                paper.rows.isNotEmpty() && paper.rows.size==link.answers.choices?.size
            val choicesInRail=(split || tall && fullRows) && link.answers.choices!=null && !previous
            var showPens by remember(board.pageId,reply?.id) { mutableStateOf(false) }
            val showTools=!previous && (if(portraitReading) showPens && board.capture==null else !quoting)
            if(previous) ReviewControls(board) { pane=QuestionPane.PROMPT }
            else if(showTools && !board.options.bottom) Toolbar(board)
            if(!previous && showTools && !board.options.bottom)HorizontalDivider(color=rule)
            if (!study && link.standby && board.desk.side==null && board.currentNote==null) WaitingLesson(board)
            Row(Modifier.fillMaxWidth().weight(1f)) {
                if(split) {
                    Column(Modifier.width((cfg.screenWidthDp*.328f).coerceIn(335f,470f).dp)
                        .fillMaxHeight().background(exam)) {
                        Box(Modifier.weight(1f)) {
                            QuestionStrip(board,pane,true,false,fullRows,{plain=true}) { pane=it }
                        }
                        if(choicesInRail) QuestionDock(board,fullRows,true) { pane=QuestionPane.FEEDBACK }
                    }
                    VerticalDivider(color=rule)
                }
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    if(showTools && board.math.opened && !board.options.bottom && board.capture==null)MathStrip(board)
                    if(study && !side) QuestionStrip(board,pane,false,tall,fullRows,{plain=true}) { pane=it }
                    if(tall && choicesInRail) QuestionDock(board,true,false) { pane=QuestionPane.FEEDBACK }
                    board.currentNote?.let { NoteHeader(board,it) }
                    if(!side)HorizontalDivider(color=rule)
                    if(!previous && study && !(ime && quoting)) DraftHeader(board,portraitReading,showPens) { showPens=!showPens }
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
                    if(previous) {
                        Text("订正会另存为笔记，原稿保持不变。",Modifier.fillMaxWidth().background(exam)
                            .padding(14.dp),textAlign=androidx.compose.ui.text.style.TextAlign.Center,fontSize=14.sp,color=muted)
                    } else {
                        if(study && !choicesInRail && !quoting)AnswerDock(board)
                        if(showTools && board.math.opened && board.options.bottom && board.capture==null)MathStrip(board)
                        if(board.selection.items.isNotEmpty())SelectedTools(board)
                        if(quoting) PaperQuotes(board)
                        else Footer(board,side && !split) { pane=if(reply==null) QuestionPane.PROMPT else QuestionPane.FEEDBACK }
                    }
                    Panels(board)
                    NoteDialogs(board)
                    board.correction?.let { CorrectionSheet(board,it) { pane=QuestionPane.PROMPT } }
                    StartGuide(board)
                    LearningHub(board)
                }
                if(!overlay) StudyPanel(board)
            }
            if(showTools && board.options.bottom) Toolbar(board)
        }
        if(overlay && board.desk.side!=null) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha=.16f)).clickable { board.desk.side=null })
            Surface(Modifier.align(Alignment.CenterEnd)) { StudyPanel(board) }
        }
        LessonViewer(board.link.lesson,board.link.prompt.isNotEmpty())
    }
}

internal enum class Glyph(val path: String) {
    HISTORY("M3 4v6h6M3 10a9 9 0 1 1 1 7M12 7v6l4 2"),
    MORE("M4 12h1M11.5 12h1M19 12h1"),
    PANE("M3 4h18v16H3ZM10 4v16M17 9l-3 3 3 3"),
    BACK("M15 5l-7 7 7 7"),
    DOWN("M6 9l6 6 6-6"),
    CHECK("M4 12l5 5L20 6"),
    MONITOR("M3 4h18v13H3ZM12 17v3M8 20h8M9 10l2 2 4-4"),
    SAVE("M5 3h14v18l-7-5-7 5Z"),
    NEXT("M4 12h16M13 5l7 7-7 7"),
    MINUS("M5 12h14"),
    LOCK("M5 10h14v11H5ZM8 10V7a4 4 0 0 1 8 0v3M12 14v3"),
    OPEN("M5 10h14v11H5ZM8 10V7a4 4 0 0 1 8 0M12 14v3"),
    BOOK("M6 3h14v18H6q-3 0-3-3V6q0-3 3-3ZM3 18q0-3 3-3h14M8 3v12M12 7h5M12 10h3"),
    ASK("M9 8a3 3 0 1 1 4.5 2.6Q12 11.5 12 13M12 16v.2M21 11a9 9 0 1 0-15 6.7L5 22l5-2.3A9 9 0 0 0 21 11Z"),
    MATH("M3 8l5-5 13 13-5 5-13-13ZM7 12l3-3M10 15l2-2M13 18l3-3"),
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
internal fun IconLine(symbol: Glyph, tint: Color, dpSize:Int=22) {
    val path = remember(symbol) { PathParser().parsePathString(symbol.path).toPath() }
    Canvas(Modifier.size(dpSize.dp)) {
        scale(size.width / 24, pivot = Offset.Zero) {
            drawPath(path, tint, style = Stroke(width = if(symbol==Glyph.MORE)2.9f else 1.75f,
                cap = StrokeCap.Round, join = StrokeJoin.Round,
                pathEffect=if(symbol==Glyph.LASSO)PathEffect.dashPathEffect(floatArrayOf(3.6f,3.2f)) else null))
        }
    }
}

@Composable
internal fun Tool(name: String, icon: Glyph, active: Boolean = false, enabled: Boolean = true,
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
        properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)) {
        Column(Modifier.fillMaxSize().background(pageWhite).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth().background(paleBlue).padding(horizontal=12.dp),
                verticalAlignment=Alignment.CenterVertically) {
                IconLine(Glyph.BOOK,navy,20)
                val title=owner.previous?.printed?.title ?: "上题"
                Text("  $title · 订正副本    "+sheet.saveLabel,Modifier.weight(1f),color=navy,
                    fontSize=17.sp,fontWeight=FontWeight.SemiBold,maxLines=2)
                if(sheet.status.contains("保存失败"))TextButton(onClick=sheet::retrySave) {Text("重试保存")}
                Button(onClick=::close,enabled=canClose,shape=curve){
                    Text(if(owner.link.prompt.isBlank())"返回画布" else "返回"+owner.link.printed.title)
                }
            }
            Toolbar(sheet,correction=true)
            if(sheet.math.opened)MathStrip(sheet)
            HorizontalDivider(color=rule)
            Row(Modifier.fillMaxWidth().padding(horizontal=18.dp),verticalAlignment=Alignment.CenterVertically) {
                if(!sheet.source?.feedback.isNullOrBlank()) TextButton(onClick={explain=!explain}) {
                    Text(if(explain)"收起讲解" else "查看讲解")
                }
                if(sheet.figure!=null)TextButton(onClick=sheet::locateFigure){Text("定位题图")}
                Spacer(Modifier.weight(1f))
                ZoomControls(sheet.camera.scale,sheet::resetCamera,sheet::zoomBy)
            }
            if(explain)sheet.source?.let { Box(Modifier.padding(horizontal=16.dp,vertical=6.dp)) { QuestionMarkdown(it.feedback,190) } }
            HorizontalDivider(color=rule)
            if(sheet.currentNote?.trash==true)Text("这份副本已移入回收站，请恢复后继续。")
            else AndroidView(factory={sheet},modifier=Modifier.fillMaxWidth().weight(1f))
            if(sheet.selection.items.isNotEmpty())SelectedTools(sheet)
            Text("批注只保存在这份笔记中",Modifier.fillMaxWidth().background(exam).padding(14.dp),
                textAlign=androidx.compose.ui.text.style.TextAlign.Center,fontSize=14.sp,color=muted)
            Panels(sheet)
        }
    }
}

@Composable
private fun SessionButton(b:InkBoard) {
    var menu by remember { mutableStateOf(false) }
    val study=b.link.prompt.isNotEmpty()
    val project=b.notebook.projects.firstOrNull { it.id==b.link.project }
    val title=if(study)project?.name ?: "随题练习" else b.currentNote?.title ?: "自由书写"
    Box {
        Row(Modifier.height(48.dp).widthIn(max=202.dp).clip(curve).clickable { menu=true }
            .padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically) {
            IconLine(if(study)Glyph.BACK else Glyph.BOOK,ink)
            Text(title,Modifier.weight(1f,fill=false).padding(horizontal=10.dp),fontSize=18.sp,fontWeight=FontWeight.SemiBold,
                color=ink,maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            IconLine(Glyph.DOWN,ink,15)
        }
        DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
            DropdownMenuItem(text={Text(if(b.link.study.current!=null)"本课与学习任务" else "学习任务")},
                onClick={menu=false;b.link.study.show(if(b.link.study.current!=null) CoursePage.LIVE else CoursePage.HOME)})
            DropdownMenuItem(text={Text("项目笔记")},onClick={menu=false;b.libraryOpen=true})
            if(study) {
                DropdownMenuItem(text={Text("保存本题")},enabled=b.saveLabel=="已存本机" && b.canRequestSubmit,
                    onClick={menu=false;b.copyPaper()})
                DropdownMenuItem(text={Text("保存与同步")},onClick={menu=false;b.desk.open(Side.STATUS)})
                DropdownMenuItem(text={Text("退出联动")},enabled=b.canRequestSubmit && !b.link.handIns.waiting && b.saveLabel=="已存本机",
                    onClick={menu=false;b.link.leave()})
            } else DropdownMenuItem(text={Text("连接电脑")},onClick={menu=false;b.desk.help=true})
        }
    }
}

@Composable
internal fun Separator() = Box(Modifier.padding(horizontal = 7.dp).size(1.dp, 24.dp).background(rule))

@Composable
private fun Toolbar(b: InkBoard, correction:Boolean=false) {
    b.capture?.let { RegionToolbar(it,b.link,b::endCapture); return }
    val pens = b.pens
    var overflow by remember { mutableStateOf(false) }
    val wide=androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp>=960
    Row(Modifier.fillMaxWidth().background(pageWhite).padding(horizontal=if(wide)18.dp else 6.dp,
        vertical=if(wide)8.dp else 4.dp),verticalAlignment=Alignment.CenterVertically) {
        if(wide && !correction) SessionButton(b)
        BoxWithConstraints(Modifier.weight(1f),contentAlignment=Alignment.Center) {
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
                Separator()
                pens.pens.forEachIndexed { i, pen ->
                    val active = pens.index == i && pens.mode == Mode.WRITE
                    val moving = dragging == i
                    Column(Modifier.width(itemWidth).height(48.dp).zIndex(if (moving) 1f else 0f)
                        .offset { IntOffset(if (moving) offset.roundToInt() else 0, 0) }
                        .clip(curve).background(if (moving) Color(0xffcce4ff) else if (active) paleBlue else Color.Transparent)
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
                        PenIllustration(pen)
                    }
                }
                Box(Modifier.size(48.dp).clip(curve)
                    .background(if(pens.mode==Mode.ERASE)paleBlue else Color.Transparent)
                    .semantics { contentDescription="橡皮"; selected=pens.mode==Mode.ERASE }
                    .clickable { if(pens.mode==Mode.ERASE)b.panel=Panel.ERASER else b.tool(Mode.ERASE) },
                    contentAlignment=Alignment.Center) { PenIllustration(null) }
                Tool("套索",Glyph.LASSO,pens.mode==Mode.LASSO) {
                    if(pens.mode==Mode.LASSO) b.panel=Panel.SELECT else b.tool(Mode.LASSO)
                }
                Tool("数学",Glyph.MATH,active=b.math.opened,click=b::toggleMath)
                if(showWidth) {
                    Separator()
                    Row(Modifier.height(48.dp).clip(curve).clickable { b.panel=Panel.PEN }
                        .padding(horizontal=9.dp),verticalAlignment=Alignment.CenterVertically) {
                        Box(Modifier.size(26.dp,(pens.current.width+1.5f).coerceIn(3f,9f).dp)
                            .background(Color(pens.current.rgb),CircleShape))
                        Text(pens.current.type.label+" "+pens.current.width,Modifier.padding(horizontal=8.dp),
                            fontSize=14.sp,color=ink,maxLines=1)
                        IconLine(Glyph.DOWN,muted,15)
                    }
                }
            }
        }
        Row(Modifier.height(48.dp).widthIn(min=48.dp).clip(curve)
            .background(if(b.gesturesLocked)paleBlue else Color.Transparent)
            .semantics { contentDescription=if(b.gesturesLocked)"解锁手势" else "锁定手势"; selected=b.gesturesLocked }
            .clickable(onClick=b::toggleGestureLock).padding(horizontal=10.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center) {
            IconLine(if(b.gesturesLocked)Glyph.LOCK else Glyph.OPEN,if(b.gesturesLocked)navy else ink,20)
            if(wide)Text("手势锁",Modifier.padding(start=6.dp),color=if(b.gesturesLocked)navy else ink,fontSize=15.sp)
        }
        if(!wide && !correction)Tool("笔记",Glyph.BOOK,active=b.currentNote!=null){b.libraryOpen=true}
        Box {
            Tool("更多工具",Glyph.MORE){overflow=true}
            DropdownMenu(expanded=overflow,onDismissRequest={overflow=false}){
                if(!correction) DropdownMenuItem(text={Text("学习任务")},onClick={overflow=false;b.link.study.show()})
                fun open(panel:Panel){overflow=false;b.panel=panel}
                if(wide && !correction) DropdownMenuItem(text={Text("项目笔记")},onClick={overflow=false;b.libraryOpen=true})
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
internal fun ZoomControls(scale:Float, reset:()->Unit, zoom:(Float)->Unit) {
    Row(verticalAlignment=Alignment.CenterVertically) {
        Tool("缩小画布",Glyph.MINUS,enabled=scale>.25f) { zoom(.8f) }
        Box(Modifier.height(48.dp).widthIn(min=60.dp).clip(curve).clickable(onClick=reset)
            .semantics { contentDescription="回到原点" },contentAlignment=Alignment.Center) {
            Text("${(scale*100).roundToInt()}%",fontSize=14.sp,color=muted)
        }
        Tool("放大画布",Glyph.ADD,enabled=scale<5f) { zoom(1.25f) }
    }
}

@Composable
private fun DraftHeader(b:InkBoard, reading:Boolean, showPens:Boolean,toggleTools:()->Unit) {
    var roleMenu by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth().background(pageWhite).padding(horizontal=if(reading)34.dp else 14.dp),
        verticalAlignment=Alignment.CenterVertically) {
        Box {
            Row(Modifier.height(52.dp).clip(curve).clickable(enabled=b.capture==null){roleMenu=true}
                .padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically) {
                val role=if(reading && b.writingRole==StepRole.DRAFT)"我的草稿" else b.link.printed.title+b.writingRole.label
                Text(role,color=if(reading)ink else muted,fontSize=if(reading)18.sp else 16.sp,
                    fontWeight=if(reading)FontWeight.SemiBold else FontWeight.Normal)
                if(b.capture==null) IconLine(Glyph.DOWN,muted,16)
            }
            DropdownMenu(expanded=roleMenu,onDismissRequest={roleMenu=false}) {
                for(role in listOf(StepRole.DRAFT,StepRole.FINAL)) {
                    DropdownMenuItem(text={Text(role.label+" · "+if(role==StepRole.DRAFT)b.roles.draft else b.roles.final)},
                        onClick={b.writeAs(role);roleMenu=false})
                }
                DropdownMenuItem(text={Text("作废 · "+b.roles.discarded+"　套索改标")},enabled=false,onClick={})
            }
        }
        if(b.capture==null) DemoButton(b.link.lesson,!b.inkPending)
        if(b.capture!=null) Text("圈选中 · 不写入原稿",fontSize=14.sp,color=navy,maxLines=1)
        else if(reading && b.link.quotes.items.isNotEmpty()) {
            TextButton(onClick=b::beginCapture,enabled=!b.link.quotes.chat.busy) {
                IconLine(Glyph.LASSO,navy,18)
                Text(" 圈选草稿")
            }
        }
        Spacer(Modifier.weight(1f))
        if(reading) {
            if(b.capture==null)Tool("书写工具",Glyph.MONO,active=showPens,click=toggleTools)
            TextButton(onClick={b.desk.open(Side.PREVIEW)}) { Text("查看完整原稿  ↗",fontSize=15.sp) }
        }
        if(!reading || showPens && b.capture==null) ZoomControls(b.camera.scale,b::resetCamera,b::zoomBy)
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
        Row(Modifier.fillMaxWidth().heightIn(min=if(wide)60.dp else 48.dp),verticalAlignment=Alignment.CenterVertically) {
            if(reopen) Tool("展开题目",Glyph.PANE,label=wide,click=open)
            if(!study && !b.link.study.trusted) TextButton(onClick={b.desk.help=true}) { Text("连接电脑") }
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
            if(!narrow && b.capture==null && b.link.study.trusted) {
                val live=b.link.study.current!=null
                TextButton(onClick={b.link.study.show(if(live)CoursePage.LIVE else CoursePage.HOME)}) {
                    Text(if(live)"主课" else "学习任务")
                }
            }
            Tool("圈选追问",Glyph.ASK,label=wide,enabled=b.capture==null,click=b::beginCapture)
            if(!study)ZoomControls(b.camera.scale,b::resetCamera,b::zoomBy)
        }
    }
}

@Composable private fun SaveIndicator(b:InkBoard,narrow:Boolean){
    val failed=b.status.contains("失败")
    val study=b.link.prompt.isNotEmpty()
    val saved=b.saveLabel=="已存本机"
    val received=study && saved && b.link.connected && b.link.acknowledged==b.stamp && b.count>0
    val color=if(failed)MaterialTheme.colorScheme.error else muted
    Row(Modifier.height(48.dp).clickable{b.desk.open(Side.STATUS)}.padding(horizontal=10.dp),
        verticalAlignment=Alignment.CenterVertically) {
        if(saved && !(received && narrow))IconLine(Glyph.CHECK,color,17)
        if(!received || !narrow)Text(" "+if(saved)"已保存" else b.saveLabel,color=color,fontSize=14.sp,maxLines=1)
        if(study && saved) {
            if(!narrow)Separator()
            if(received)IconLine(Glyph.MONITOR,muted,18)
            Text(when {
                !b.link.connected -> " 离线"
                received -> " 电脑已收稿"
                b.count==0 -> " 已连接"
                else -> " 待同步"
            },color=if(b.link.connected)color else Color(0xff99520e),fontSize=14.sp,maxLines=1)
        }
    }
}

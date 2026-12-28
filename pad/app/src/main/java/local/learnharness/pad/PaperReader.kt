package local.learnharness.pad

import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt
import local.learnharness.pad.PaperStyle.navy
import local.learnharness.pad.PaperStyle.ink
import local.learnharness.pad.PaperStyle.paleBlue
import local.learnharness.pad.PaperStyle.muted
import local.learnharness.pad.PaperStyle.rule
import local.learnharness.pad.PaperStyle.pageWhite
import local.learnharness.pad.PaperStyle.exam
import local.learnharness.pad.PaperStyle.curve

internal enum class QuestionPane { PROMPT, FEEDBACK, CLOSED }

@Composable
internal fun ReviewControls(board:InkBoard,back:()->Unit) {
    val snapshot=board.previous
    val busy=board.preparingCopy
    androidx.activity.compose.BackHandler(enabled=board.correction==null && board.draft==null &&
        board.desk.side==null && !busy,onBack=back)
    val narrow=androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp<550
    Row(Modifier.fillMaxWidth().background(paleBlue).padding(horizontal=if(narrow)6.dp else 26.dp,vertical=10.dp),
        verticalAlignment=Alignment.CenterVertically) {
        if(!narrow)IconLine(Glyph.LOCK,navy,20)
        Text(" 上题原稿",color=navy,fontSize=18.sp,fontWeight=FontWeight.SemiBold)
        Text("只读",Modifier.padding(start=8.dp).border(1.dp,Color(0xffabbfdc),RoundedCornerShape(4.dp))
            .padding(horizontal=6.dp,vertical=2.dp),fontSize=13.sp,color=navy)
        Spacer(Modifier.weight(1f))
        if(!narrow && snapshot!=null)TextButton(onClick={board.copyPrevious()},enabled=!busy) { Text("保存上题") }
        TextButton(onClick=board::correctPrevious,enabled=snapshot!=null && !busy && !board.link.checking &&
            !board.link.handIns.waiting && board.canRequestSubmit && board.saveLabel=="已存本机") {
            if(!narrow)IconLine(Glyph.MONO,navy,17)
            Text(if(busy)"正在保存…" else " 订正上题")
        }
        Button(onClick=back,enabled=!busy,shape=curve,contentPadding=PaddingValues(horizontal=14.dp)) {
            Text(if(narrow)"返回本题" else "返回"+board.link.printed.title)
            if(!narrow)IconLine(Glyph.NEXT,pageWhite,18)
        }
    }
}

@Composable
internal fun QuestionDock(board:InkBoard, fullRows:Boolean, rail:Boolean, open:()->Unit) {
    val focus=LocalFocusManager.current
    val review:(()->Unit)?=if(board.link.feedback.previous!=null) ({
        focus.clearFocus(force=true)
        board.desk.side=null
        open()
    }) else null
    Column(Modifier.background(exam).padding(horizontal=if(!fullRows)0.dp else if(rail)26.dp else 38.dp)
        .padding(top=6.dp,bottom=if(rail)22.dp else 12.dp)) {
        AnswerDock(board,compact=true,fullRows=fullRows,review=review)
    }
}

@Composable
internal fun QuestionStrip(board: InkBoard, pane: QuestionPane, rail:Boolean, tall:Boolean,
                          fullRows:Boolean, plain:()->Unit, select: (QuestionPane) -> Unit) {
    val link=board.link
    val feedback=link.feedback
    val quotes=link.quotes
    val reply=quotes.snapshot ?: feedback.current
    val shown=reply ?: feedback.previous
    val expanded=pane==QuestionPane.PROMPT
    val reading=pane==QuestionPane.FEEDBACK
    val focus=LocalFocusManager.current
    var waiting by remember(link.prompt) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    val prior=reading && reply==null && shown!=null
    val paper=if(prior)board.previous?.printed ?: PaperQuestion() else link.printed
    val composing=quotes.items.isNotEmpty() || board.capture!=null
    val typing=WindowInsets.ime.getBottom(LocalDensity.current)>0 && (composing || link.written.kind.isNotEmpty())
    val portrait=tall && !rail
    val screen=androidx.compose.ui.platform.LocalConfiguration.current
    val compact=!rail && !tall
    val heading=if(portrait && reading && !prior)board.notebook.projects.firstOrNull { it.id==link.project }?.name else null
    val pad=when { portrait -> 36.dp; compact -> 12.dp; screen.screenWidthDp<1000 -> 20.dp; else -> 29.dp }
    Column(Modifier.fillMaxWidth().background(exam)) {
        if(!prior) Row(Modifier.fillMaxWidth().background(if(portrait && reading)pageWhite else exam)
            .padding(start=pad,end=(pad-10.dp).coerceAtLeast(0.dp))
            .height(if(rail && screen.screenHeightDp>655)86.dp else if(portrait && !typing)64.dp else 48.dp),
            verticalAlignment=Alignment.CenterVertically) {
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically) {
                if(portrait && reading) {
                    Tool("返回题干",Glyph.BACK) { select(QuestionPane.PROMPT) }
                    if(!heading.isNullOrBlank()) {
                        Text(heading,Modifier.widthIn(max=178.dp),fontSize=18.sp,fontWeight=FontWeight.Bold,
                            maxLines=1,overflow=androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        Separator()
                    }
                }
                Text(paper.title,color=ink,fontWeight=FontWeight.SemiBold,fontSize=if(compact)16.sp else 21.sp)
                if(paper.total.isNotEmpty() && !reading) Text("  / "+paper.total, color=muted,fontSize=16.sp)
                if(!reading && !compact) link.answers.choices?.let {
                    Separator()
                    Text(if(it.multi)"多选" else "单选",fontSize=14.sp,color=muted)
                }
                if(reading && !portrait)TextButton(onClick={select(QuestionPane.PROMPT)}){ Text("题干") }
                if(!reading && reply!=null)TextButton(onClick={select(QuestionPane.FEEDBACK)}){ Text("AI 反馈") }
                if(!fullRows && !reading && reply==null && shown!=null)TextButton(
                    enabled=board.canRequestSubmit && !composing && !board.inkPending && !link.handIns.waiting,onClick={
                        focus.clearFocus(force=true)
                        board.desk.side=null
                        select(QuestionPane.FEEDBACK)
                    }) { Text("上题反馈") }
                if(!reading && link.hasFigure && reply?.next==null)TextButton(onClick=link::locateFigure){Text("题图")}
            }
            if(portrait && reading && link.answers.accepted && link.connected) {
                IconLine(Glyph.CHECK,muted,18)
                Text(" 已提交",color=muted,fontSize=14.sp,modifier=Modifier.padding(end=14.dp))
                if(!composing && (reply?.phase=="done" || reply?.phase=="error")) {
                    TextButton(enabled=board.canRequestSubmit && board.saveLabel=="已存本机",onClick=board::copyPaper) {
                        IconLine(Glyph.SAVE,navy,17)
                        Text(" 保存本题",fontSize=15.sp)
                    }
                }
            }
            if(!composing) reply?.next?.let { ticket ->
                FilledTonalButton(onClick={feedback.advance(ticket)},enabled=link.connected && feedback.request==null,
                    shape=curve,contentPadding=PaddingValues(horizontal=14.dp),modifier=Modifier.height(48.dp)) {
                    Text(if(reply.practice)"再练一道" else "下一题",fontWeight=FontWeight.SemiBold)
                    IconLine(Glyph.NEXT,navy,18)
                }
            }
            Box {
                Tool("本题操作",Glyph.MORE){menu=true}
                DropdownMenu(expanded=menu,onDismissRequest={menu=false}) {
                    if(!prior && link.hasFigure) DropdownMenuItem(text={Text("定位题图")},onClick={menu=false;link.locateFigure()})
                    if(board.capture==null) {
                        if(link.study.trusted)DropdownMenuItem(text={Text("主课与学习任务")},
                            onClick={menu=false;link.study.show(if(link.study.current!=null)CoursePage.LIVE else CoursePage.HOME)})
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
            Tool(if(pane==QuestionPane.CLOSED)"展开题目" else "收起阅读",Glyph.PANE,label=compact && pane==QuestionPane.CLOSED) {
                select(if(prior || pane==QuestionPane.CLOSED) QuestionPane.PROMPT else QuestionPane.CLOSED)
            }
        }
        if(portrait && reading && !prior) HorizontalDivider(color=rule)
        val notice=when {
            waiting -> "请抬笔并等保存完成后再退出"
            prior -> if(link.connected)"" else "连接中断 · 仍可在本机订正上题"
            !link.connected && link.answers.accepted -> link.submissionLabel+
                if(reply?.phase=="done") " · 电脑离线" else " · 重连后继续接收讲解"
            !link.connected && (link.handIns.waiting || link.checking) -> link.submissionLabel
            !link.connected && (link.handIns.refused || link.answers.notSent || link.written.notSent) ->
                "本次未提交 · 可继续写，重连后请重新提交"
            !link.connected -> "连接中断 · 继续写，重连后同步"
            feedback.request!=null -> "正在切题 · 请抬笔"
            link.answers.accepted && reply==null -> link.submissionLabel+" · 正在等待讲解"
            link.submissionLabel.isNotBlank() && !reading -> link.submissionLabel
            else -> ""
        }
        if(notice.isNotEmpty()) Text(notice,Modifier.padding(horizontal=pad,vertical=4.dp),
            color=if(link.connected)navy else Color(0xff99520e),fontSize=13.sp)
        val limit=when {
            rail -> 2400
            typing -> if(portrait)116 else 70
            portrait -> (screen.screenHeightDp * (if(reading) .345f else .36f)).roundToInt().coerceAtMost(520)
            else -> 160
        }
        val area=if(rail)Modifier.weight(1f) else Modifier.heightIn(max=limit.dp)
        if(pane!=QuestionPane.CLOSED) Box(area.fillMaxWidth().padding(horizontal=pad,vertical=if(compact)4.dp else 10.dp)) {
            // Keep this question's DOM, including horizontal formula scroll, mounted during review.
            val current=link.printed
            key(board.pageId,link.prompt) {
                val options=if(fullRows)current.rows else emptyList()
                val text=if(fullRows)current.stem else current.withOptions
                val answers=if(expanded && fullRows)link.answerRows() else null
                QuestionMarkdown(text,limit,quotes,reply,visible=expanded,style=if(compact)"" else "exam",
                    options=options,rows=if(composing)answers?.copy(enabled=false) else answers,
                    onChoice={token,index->
                        if(link.answerRows()?.enabled==true && board.capture==null && !board.reviewing && quotes.items.isEmpty())
                            link.answers.tap(token,index)
                    },onTypesetFailure=plain)
            }
            if(reading && shown!=null) key(shown.id) {
                Column(Modifier.fillMaxWidth()) {
                    if(!typing && !compact && paper.stem.isNotBlank()) {
                        val stemLimit=when {
                            rail -> 185
                            portrait -> (limit/2).coerceIn(100,195)
                            else -> 94
                        }
                        QuestionMarkdown(paper.stem,stemLimit,if(prior)null else quotes,reply,style="stem")
                    }
                    Row(Modifier.padding(vertical=if(typing)0.dp else 9.dp),
                        verticalAlignment=Alignment.CenterVertically) {
                        Text(if(prior)"上题反馈" else "AI 反馈",fontSize=if(compact)16.sp else 20.sp,
                            fontWeight=FontWeight.SemiBold,color=ink)
                        val choice=if(prior)board.previous?.draft?.answer.orEmpty() else link.answerSummary()
                        if(choice.matches(Regex("[A-Z](?:、[A-Z]){0,25}")))Text("  已选 "+choice,
                            Modifier.weight(1f,fill=false),fontSize=14.sp,color=navy,maxLines=1)
                        if(!prior && shown.phase!="done") Text("  "+shown.label,
                            fontSize=13.sp,color=if(shown.phase=="error")MaterialTheme.colorScheme.error else muted)
                        else if(!prior && !portrait && link.answers.accepted)Text("  已提交",fontSize=14.sp,color=muted)
                    }
                    if(shown.text.isNotBlank()) QuestionMarkdown(shown.text,limit,reply?.let{quotes},reply,"feedback",style="lecture")
                    else Text(when {
                        shown.phase=="error" -> "反馈中断，请在电脑检查回复。"
                        prior || shown.phase=="done" -> "已提交，暂未收到这题的文字讲解。"
                        else -> "等待讲解…"
                    },color=muted)
                }
            }
        }
        if(!portrait && !composing && !typing && reading && (reply?.phase=="done" || reply?.phase=="error")) {
            TextButton(enabled=board.canRequestSubmit && board.saveLabel=="已存本机",onClick=board::copyPaper,
                modifier=Modifier.padding(start=pad-8.dp)) {
                IconLine(Glyph.SAVE,navy,18)
                Text(" 保存本题")
            }
        }
        if(!prior && board.capture==null && !typing && !(portrait && composing))Box(Modifier.padding(horizontal=pad)) {
            QuoteBar(link,expanded||reading && reply!=null,board::beginCapture)
        }
    }
}

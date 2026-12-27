package local.learnharness.pad

import android.content.SharedPreferences
import android.os.SystemClock
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

internal class WrittenAnswer(private val prefs:SharedPreferences) {
    private var key=""
    private var sent:String?=null
    private var lastEdit=0L
    var text by mutableStateOf("")
        private set
    var remote by mutableStateOf("")
        private set
    var base by mutableStateOf("")
        private set
    var kind by mutableStateOf("")
        private set
    var ready by mutableStateOf(false)
    var pending by mutableStateOf(false)
    var uncertain by mutableStateOf(false)
    var notSent by mutableStateOf(false)
        private set
    private var token=""
    private var submitVersion=""
    private var sentAt=0L
    val conflict get()=remote!=base && text!=remote
    val synced get()=text==remote
    fun canSubmit(b:InkBoard)=ready && !pending && !uncertain && !b.link.checking && !b.link.handIns.waiting && synced &&
        (text.isNotBlank() || (if(kind=="thinking") b.count>0 else b.roles.final>0 || b.roles.draft>0))
    private fun save() {
        prefs.edit().putString("answer.$key",JSONObject().put("text",text).put("base",base).toString()).apply()
    }
    fun edit(value:String) {
        if(pending || value.length>16000) return
        text=value
        lastEdit=SystemClock.elapsedRealtime()
        if(text==remote) base=remote
        save()
    }
    fun choose(local:Boolean) {
        base=remote
        if(!local) text=remote
        sent=null
        save()
    }
    fun reset() {
        key=""; kind=""; text=""; base=""; remote=""; token=""; sent=null
        pending=false; ready=false; uncertain=false; notSent=false
    }
    fun submit(version:String,finishingStroke:Boolean=false) {
        if(ready && synced && !pending && !uncertain) {
            submitVersion=if(finishingStroke)"finishing" else version
            pending=true
            notSent=false
        }
    }
    fun cancelQueued() {
        if(pending && submitVersion.isNotEmpty()) { pending=false; notSent=true; submitVersion="" }
    }
    fun lost() {
        ready=false
        if(pending && submitVersion.isEmpty()) uncertain=true
        else if(pending) { pending=false; notSent=true }
        submitVersion=""
    }
    fun confirm() { pending=false; uncertain=false; ready=false; notSent=false }
    fun sync(page:String,offer:JSONObject?,version:String,canSend:Boolean,hasInk:Boolean):JSONObject? {
        if(offer==null) { lost(); if(!uncertain) kind=""; return null }
        val incoming=offer.getString("text")
        if(key!=page) {
            reset()
            key=page
            val old=prefs.getString("answer.$page",null)?.let(::JSONObject)
            text=old?.optString("text") ?: incoming
            base=old?.optString("base") ?: incoming
        }
        kind=offer.getString("kind")
        val next=offer.getString("token")
        if(pending && (token!=next || submitVersion.isEmpty() && SystemClock.elapsedRealtime()-sentAt>=8000)) lost()
        if(uncertain) return null
        token=next
        if(incoming!=remote || text==incoming && base!=incoming) {
            if((text==base && incoming.isNotBlank()) || incoming==text) { text=incoming; base=incoming; sent=null }
            else if(incoming==sent) { base=incoming; sent=null }
            remote=incoming
            save()
        }
        ready=offer.optBoolean("ready")
        val result=JSONObject().put("token",token).put("text",text)
        if(pending) {
            if(submitVersion.isEmpty()) return null
            if(!canSend) return null
            if(!ready || !synced || (submitVersion!="finishing" && submitVersion!=version) ||
                (text.isBlank() && !hasInk)) { cancelQueued(); return null }
            submitVersion=""
            sentAt=SystemClock.elapsedRealtime()
            return result.put("submit",true).put("version",version)
        }
        if(conflict || synced || SystemClock.elapsedRealtime()-lastEdit<350) return null
        sent=text
        return result
    }
}

@Composable
internal fun AnswerDock(b:InkBoard, compact:Boolean=false,fullRows:Boolean=false,review:(()->Unit)?=null) {
    val link=b.link
    val w=link.written
    val choices=link.answers.choices
    // Do not show a hand-in action next to the quote composer. Dismissing
    // the quote restores the same host selection and confidence.
    if(link.feedback.current!=null || link.answers.accepted || b.capture!=null || link.quotes.items.isNotEmpty()) return
    var expanded by remember(b.pageId) { mutableStateOf(false) }
    var preview by remember(b.pageId) { mutableStateOf(false) }
    if(choices!=null && !link.handIns.waiting)link.recall.hint?.let { pick ->
        Row(Modifier.fillMaxWidth().padding(horizontal=6.dp),verticalAlignment=Alignment.CenterVertically) {
            Text("上次选 ${pick.summary} · 未提交",Modifier.weight(1f),fontSize=14.sp,color=PaperStyle.muted)
            TextButton(onClick={link.recall.recover(link.answerRows(),link.confidence.value,pick)},
                enabled=link.answerRows()?.enabled==true) {
                Text(if(link.recall.busy)"正在恢复…" else "恢复选择")
            }
        }
    }
    ConfidenceBar(link.confidence, link.connected && !link.recall.busy && link.answers.pending == null &&
        !link.answers.uncertain && !w.pending && !w.uncertain && !link.handIns.waiting,fullRows)
    if(fullRows && choices!=null) {
        Spacer(Modifier.height(14.dp))
        AnswerBar(link,b.canRequestSubmit,true,review,canReview=!b.inkPending)
        return
    }
    if(w.conflict) {
        Text("电脑也修改了答案 · "+w.remote.take(150),color=MaterialTheme.colorScheme.error)
        Row {
            TextButton(onClick={ w.choose(true) }) { Text("采用平板输入") }
            TextButton(onClick={ w.choose(false) }) { Text("采用电脑输入") }
        }
    }
    if(expanded && w.kind.isNotEmpty()) {
        if(preview) QuestionMarkdown(w.text,128)
        else OutlinedTextField(w.text,w::edit,Modifier.fillMaxWidth().padding(horizontal=12.dp),maxLines=4,
            label={ Text(if(w.kind=="thinking") "本题思考" else "本题答案 · 可用 Markdown 和公式") },enabled=!w.pending)
        Row(Modifier.horizontalScroll(rememberScrollState())) {
            TextButton(onClick={preview=!preview}) { Text(if(preview) "编辑" else "预览公式") }
            for (symbol in listOf("x","y","π","√","²","³","±","≠","≤","≥","∞","$\\frac{}{}$","^{}","_{}"))
                TextButton(onClick={w.edit(w.text+symbol);preview=false}) {Text(symbol)}
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically) {
        if(!compact) TextButton(onClick={b.desk.open(Side.PREVIEW)}) { Text("预览稿") }
        when {
            choices!=null -> Box(Modifier.weight(1f)) { AnswerBar(link,b.canRequestSubmit) }
            w.kind.isNotEmpty() -> {
                TextButton(onClick={expanded=!expanded},modifier=Modifier.weight(1f)) {
                    Text((if(expanded) "收起输入" else if(w.kind=="thinking") "填写思考" else "填写答案")+
                        "  "+w.text.take(45)+(if(!w.synced) " · 待同步" else ""),maxLines=1)
                }
                if(w.uncertain && !link.handIns.supported) TextButton(onClick=w::confirm) { Text("已在电脑核对未提交") }
                Button(onClick={w.submit(b.stamp,b.inkPending)},enabled=link.connected && link.confidence.pending == null && w.canSubmit(b) && b.canRequestSubmit) {
                    Text(when {
                        w.uncertain && link.handIns.inFlight && link.connected -> "提交中…"
                        w.uncertain -> "结果待核对"
                        w.pending -> "正在确认提交结果"
                        !link.connected -> "等待重连"
                        w.notSent || link.handIns.refused -> "重新提交"
                        w.kind=="thinking" -> "提交思考"
                        w.text.isBlank() && b.roles.final==0 && b.roles.draft==0 -> "填写答案或手写"
                        w.text.isBlank() && b.roles.final==0 -> "提交手写稿"
                        w.text.isBlank() && b.roles.final>0 -> "提交手写答卷"
                        else -> "提交答案"
                    })
                }
            }
            else -> Text("请在电脑当前题目中填写答案并提交，手写过程将随答案附上。",fontSize=14.sp)
        }
    }
}

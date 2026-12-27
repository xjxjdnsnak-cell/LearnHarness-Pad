package local.learnharness.pad

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.json.JSONObject

/** A ticket is valid only for the desktop's current question, ordering and checked rows. */
internal data class Choices(val token: String, val size: Int, val multi: Boolean,
                            val selected: Set<Int>, val ready: Boolean) {
    companion object {
        fun parse(data: JSONObject?): Choices? {
            if (data == null) return null
            val size = data.getInt("size")
            val indices = data.getJSONArray("selected")
            val multi = data.getBoolean("multi")
            require(size in 1..26 && indices.length() <= if (multi) size else 1)
            val selected = (0 until indices.length()).map { indices.getInt(it) }.toSet()
            require(selected.all { it in 0 until size })
            return Choices(data.getString("token"),size,multi,selected,data.getBoolean("ready"))
        }
    }
}

/** One ticket supplies both the typeset rows and the folded numeric dock. */
internal data class AnswerRows(val choice:Choices,val pending:Int?,val enabled:Boolean) {
    fun checked(i:Int)=when {
        pending==null || pending==AnswerControl.SUBMIT -> i in choice.selected
        !choice.multi -> i==pending
        else -> (i in choice.selected) xor (i==pending)
    }
}

internal fun PadLink.answerRows():AnswerRows? {
    val choice=answers.choices ?: return null
    val pending=answers.pending
    val enabled=connected && !recall.busy && feedback.current==null && !handIns.waiting && confidence.pending==null &&
        pending==null && !answers.accepted && !answers.uncertain
    return AnswerRows(choice,pending,enabled)
}

internal class AnswerControl {
    var choices by mutableStateOf<Choices?>(null)
        private set
    var pending by mutableStateOf<Int?>(null)
        private set
    var accepted by mutableStateOf(false)
        private set
    private var sent = false
    private var sentAt = 0L
    var uncertain by mutableStateOf(false)
    var notSent by mutableStateOf(false)
        private set

    fun reset() {
        choices = null
        accepted = false
        uncertain=false
        notSent=false
        clearTap()
    }

    fun cancelQueued() {
        if(!sent && pending==SUBMIT) { notSent=true; clearTap() }
    }

    fun cancel() {
        if(pending==SUBMIT) { if(sent) uncertain=true else notSent=true }
        clearTap()
        choices = choices?.copy(ready = false)
    }

    private fun clearTap() {
        pending = null
        sent = false
    }

    fun tap(ticket: String, index: Int) {
        val current = choices ?: return
        if (accepted || uncertain || pending != null || current.token != ticket) return
        if (index == SUBMIT) {
            if (!current.ready || current.selected.isEmpty()) return
        } else if (index !in 0 until current.size) return
        notSent=false
        pending = index
    }

    fun confirm() {
        accepted = true
        uncertain=false
        notSent=false
        clearTap()
    }

    // Never retry a click. A new ticket supersedes both queued and in-flight taps.
    fun sync(next: Choices?, paperReady: Boolean, now:Long=System.nanoTime()): Int? {
        if (next != choices || (sent && now-sentAt>=8_000_000_000L)) {
            if(pending==SUBMIT) { if(sent) uncertain=true else notSent=true }
            clearTap()
            choices = next
        }
        val index = pending ?: return null
        if (sent || next == null || accepted) return null
        if (index == SUBMIT && !paperReady) return null
        sent = true
        sentAt=now
        return index
    }

    companion object { const val SUBMIT = -1 }
}

@Composable
internal fun AnswerBar(link: PadLink, canRequest:Boolean, fullRows:Boolean=false,
                       review:(()->Unit)?=null, canReview:Boolean=false) {
    val model = link.answers
    val rows = link.answerRows() ?: return
    val choice = rows.choice
    val pending = rows.pending
    val enabled = rows.enabled
    val navy = MaterialTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth().padding(vertical=2.dp), verticalAlignment=Alignment.CenterVertically,
        horizontalArrangement=Arrangement.spacedBy(10.dp)) {
        if(fullRows) {
            if(review!=null) TextButton(onClick=review,
                contentPadding=PaddingValues(horizontal=4.dp),enabled=canReview && canRequest && !link.handIns.waiting && pending==null) {
                IconLine(Glyph.HISTORY,Color(0xff506484),19)
                Text(" 上题反馈",fontSize=15.sp)
            }
        } else key(link.prompt) {
            if(choice.multi) Text("多选",color=navy,fontSize=13.sp)
            Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(3.dp)) {
                for (i in 0 until choice.size) {
                    val selected = rows.checked(i)
                    val shape = RoundedCornerShape(if (choice.multi) 6.dp else 14.dp)
                    Box(Modifier.size(48.dp).clip(shape)
                        .background(if (selected) navy else Color.White)
                        .border(1.dp,if (selected) navy else Color(0xffc5d0df),shape)
                        .toggleable(selected,enabled,if (choice.multi) Role.Checkbox else Role.RadioButton) {
                            model.tap(choice.token,i)
                        },contentAlignment=Alignment.Center) {
                        Text(('A'+i).toString(),color=if (selected) Color.White else navy,
                            fontSize=17.sp,fontWeight=FontWeight.Bold)
                    }
                }
            }
        }
        if(model.uncertain && !link.handIns.supported) TextButton(onClick={model.uncertain=false}) { Text("请核对电脑 · 确认未提交") }
        Button(onClick={ model.tap(choice.token,AnswerControl.SUBMIT) },
            enabled=enabled && canRequest && choice.ready && choice.selected.isNotEmpty(),
            contentPadding=PaddingValues(horizontal=12.dp),
            modifier=if(fullRows)Modifier.weight(1f).height(54.dp) else Modifier.height(48.dp),
            shape=RoundedCornerShape(8.dp)) {
            Text(when {
                model.accepted -> "电脑已接收"
                model.uncertain && link.handIns.inFlight && link.connected -> "提交中…"
                model.uncertain -> "待确认"
                !link.connected -> "等待重连"
                (link.handIns.refused || model.notSent) && pending==null -> "重新提交"
                pending == AnswerControl.SUBMIT -> "提交中…"
                pending != null -> "同步中…"
                else -> "提交"
            },fontWeight=FontWeight.Bold,fontSize=if(fullRows)18.sp else 15.sp)
        }
    }
}


// Bind each change to the exact visible host draft. Never retry stale edits.
internal class ConfidenceControl {
    var value by mutableStateOf<Int?>(null)
        private set
    var pending by mutableStateOf<Int?>(null)
        private set
    private var token: String? = null
    private var sentAt: Long? = null

    fun select(stop: Int) {
        if (value != null && stop != value && stop in stops && pending == null) pending = stop
    }

    fun reset() {
        value = null
        pending = null
        token = null
        sentAt = null
    }

    fun sync(next: String?, stop: Int?, now: Long = System.nanoTime()): Int? {
        if (next.isNullOrBlank() || stop !in stops) { reset(); return null }
        if (next != token || value != stop || sentAt?.let { now-it >= 4_000_000_000L } == true) {
            reset()
            token = next
            value = stop
        }
        if (sentAt != null) return null
        return pending?.also { sentAt = now }
    }

    companion object { val stops = listOf(0,30,50,70,90,100) }
}

@Composable
internal fun ConfidenceBar(model: ConfidenceControl, enabled: Boolean, compact:Boolean=false) {
    val selected = model.pending ?: model.value ?: return
    val primary = MaterialTheme.colorScheme.primary
    val muted=MaterialTheme.colorScheme.onSurfaceVariant
    Column(Modifier.fillMaxWidth().padding(horizontal=if(compact)0.dp else 12.dp)) {
        Text(if (model.pending==null)"把握度" else "把握度 · 同步中",fontSize=14.sp,color=muted)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)) {
            for (stop in ConfidenceControl.stops) {
                val active=stop==selected
                Box(Modifier.weight(1f).height(48.dp)
                    .toggleable(active,enabled=enabled && model.pending==null,role=Role.RadioButton) {
                        model.select(stop)
                    },contentAlignment=Alignment.Center) {
                    if(active) Box(Modifier.fillMaxWidth().height(32.dp)
                        .background(MaterialTheme.colorScheme.secondaryContainer,RoundedCornerShape(6.dp)))
                    Text("$stop%", color=if(active)primary else muted,fontSize=14.sp,
                        fontWeight=if(active)FontWeight.SemiBold else FontWeight.Normal,maxLines=1)
                }
            }
        }
    }
}

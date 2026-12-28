package local.learnharness.pad

import androidx.compose.runtime.*
import org.json.JSONObject

internal data class Feedback(val id: String, val revision: String, val text: String,
                             val phase: String, val next: String?, val practice:Boolean=false) {
    val label: String get() = when (phase) {
        "waiting" -> "AI 正在准备反馈…"
        "advancing" -> "正在等待电脑打开下一题…"
        "streaming" -> "AI 反馈 · 生成中"
        "error" -> "反馈中断 · 请在电脑检查"
        else -> "AI 反馈"
    }
}

// Kept in memory for this link only. Ink and feedback never share the drawing history.
internal class FeedbackState {
    var current by mutableStateOf<Feedback?>(null)
        private set
    var previous by mutableStateOf<Feedback?>(null)
        private set
    var request by mutableStateOf<String?>(null)
        private set

    fun reset() {
        previous = null
        current = null
        cancel()
    }

    fun switchPage() {
        // A submitted check can produce a next question without free-form
        // teaching text. Keep its ink and answer reachable from the next page.
        previous = current
        current = null
        cancel()
    }

    fun advance(ticket: String) {
        if (ticket == current?.next) request = ticket
    }

    fun cancel() { request = null }

    fun update(item: Feedback?) {
        if (item?.id != current?.id || item?.next != current?.next) cancel()
        current = item
    }

    fun receive(packet: JSONObject?) {
        if (packet == null) return update(null)
        val id = packet.getString("id")
        val revision = packet.getString("revision")
        val text = if (packet.has("text")) packet.getString("text") else
            current?.takeIf { it.id == id && it.revision == revision }?.text ?: return update(null)
        require(text.length <= 48000)
        update(Feedback(id,revision,text,packet.getString("phase"),packet.optString("next").ifEmpty { null },packet.optBoolean("practice")))
    }
}

package local.learnharness.pad

import android.content.SharedPreferences
import androidx.compose.runtime.*
import java.security.MessageDigest
import org.json.JSONObject

// Only remember confirmed *draft* rows for this permission, occurrence and
// printed order. We don't keep the prompt, synthetic clicks or submit tickets.
internal data class Pick(val rows: Set<Int>, val level: Int?) {
    val letters get() = rows.sorted().joinToString("、") { ('A' + it).toString() }
    val summary get() = letters + (level?.let { " · $it%" } ?: "")
    fun pack() = letters + "|" + (level ?: "")

    companion object {
        fun read(value: String?, choice: Choices): Pick? {
            if (value == null) return null
            val letters = value.substringBefore("|").split("、")
            val rows = letters.map { (it.singleOrNull() ?: return null) - 'A' }.toSet()
            if (rows.size != letters.size || (!choice.multi && rows.size > 1) ||
                rows.any { it !in 0 until choice.size }) return null
            val level = value.substringAfter("|","").toIntOrNull()
            if (level != null && level !in ConfidenceControl.stops) return null
            return Pick(rows, level)
        }
        fun page(grant: String, key: String, prompt: String, figure: String): String {
            val message = listOf(grant,key,figure,prompt).joinToString("\u0000")
            return "unanswered." + MessageDigest.getInstance("SHA-256").digest(message.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    }
}

// A tap on "恢复选择" is a new user intent. Send each ordinary control once,
// require an exact acknowledgement between changes, never emit SUBMIT.
internal class PickRestore(private val target: Pick, first: Choices, level: Int?) {
    private var token = first.token
    private var observed = Pick(first.selected,level)
    private var expected: Pick? = null
    private var limit = 0L
    var done = false
        private set
    data class Step(val index: Int? = null, val confidence: Int? = null)

    fun next(c: Choices, level: Int?, now: Long): Step? {
        if (done) return null
        val live = Pick(c.selected,level)
        val sent = expected
        if (sent != null && c.token == token && live == observed && now < limit) return null
        if (sent == null && (c.token != token || live != observed || live.rows.isNotEmpty()) ||
            sent != null && (c.token == token || live != sent || now >= limit) ||
            !target.rows.containsAll(live.rows) || target.rows.any { it !in 0 until c.size } ||
            (target.rows.size > 1 && !c.multi)) {
            done = true
            return null
        }
        observed = live
        token = c.token
        limit = now + 4500
        if (target.level != null && level != null && level != target.level) {
            expected = live.copy(level = target.level)
            return Step(confidence = target.level)
        }
        val row = (target.rows - live.rows).minOrNull()
        if (row == null) { done = true; return null }
        expected = live.copy(rows = live.rows + row)
        return Step(index = row)
    }
}

internal class ChoiceRecall(private val prefs: SharedPreferences) {
    private var slot = ""
    private var fresh = false
    private var last: Pick? = null
    var hint by mutableStateOf<Pick?>(null)
        private set
    private var restore by mutableStateOf<PickRestore?>(null)
    val busy get() = restore != null
    fun open(name: String = "") {
        slot = name
        fresh = true
        last = null
        hint = null
        restore = null
    }
    fun cancel() { restore = null }
    fun recover(rows: AnswerRows?, level: Int?, pick: Pick) {
        if (rows?.enabled == true && rows.choice.selected.isEmpty() && hint == pick)
            restore = PickRestore(pick,rows.choice,level)
    }
    fun sync(c: Choices?, level: Int?, accepted: Boolean, available: Boolean): JSONObject? {
        if (slot.isEmpty()) return null
        if (accepted) {
            prefs.edit().remove(slot).apply()
            open()
            return null
        }
        if (c == null || !available) { cancel(); return null }
        if (fresh) {
            fresh = false
            if (c.selected.isEmpty()) hint = Pick.read(prefs.getString(slot,null),c)
        }
        restore?.let { action ->
            val step = action.next(c,level,android.os.SystemClock.elapsedRealtime())
            if (!action.done) return step?.let { JSONObject().put("token",c.token)
                .put("index",it.index).put("confidence",it.confidence) }
            cancel()
        }
        if (c.selected.isNotEmpty()) {
            hint = null
            val now = Pick(c.selected,level)
            if (last != now) {
                prefs.edit().putString(slot,now.pack()).apply()
                last = now
            }
        } else if (last != null) {
            // A deliberate deselection in the live host wins.
            prefs.edit().remove(slot).apply()
            last = null
        }
        return null
    }
}

package local.learnharness.pad

import androidx.compose.runtime.*
import org.json.JSONObject

internal data class LessonDemo(val id: String, val title: String, val html: String?=null, val large:Boolean=false)

// An in-memory attachment to the current live session only. The desktop
// advertises a label; the document isn't requested until the student opens it.
internal class Lesson {
    var demo by mutableStateOf<LessonDemo?>(null)
        private set
    var viewing by mutableStateOf(false)
        private set
    var check by mutableStateOf<String?>(null)
        private set
    var opening by mutableStateOf(false)
        private set
    private var owner=""
    private var pending:String?=null
    private var deadline=0L
    var offline by mutableStateOf(false)
        private set

    fun show() { if (demo!=null) viewing=true }
    fun hide() { if(offline) clear() else viewing=false }
    fun disconnected() {
        if(!viewing || demo?.html==null) return clear()
        // A slider already running on the Pad has no network dependency.
        // Preserve its position, but never queue a click across a reconnect.
        check=null; opening=false; pending=null
        offline=true
    }
    fun requestCheck(now:Long=System.nanoTime()) {
        val ticket=check ?: return
        if (opening) return
        deadline=now+4_000_000_000L
        pending=ticket
        opening=true
    }
    fun clear() {
        demo=null; viewing=false; owner=""; offline=false
        check=null; opening=false; pending=null
    }

    fun receive(client:String, item:LessonDemo?, ticket:String?, now:Long=System.nanoTime()):String? {
        if(client!=owner) { clear(); owner=client }
        offline=false
        if(item?.id!=demo?.id) { viewing=false; demo=item }
        else if(item!=null && item.html!=null && demo?.html==null) demo=item
        if(ticket!=check || now>=deadline) {
            check=ticket
            pending=null
            opening=false
        }
        val action=pending
        pending=null
        return action
    }

    fun exchange(request:JSONObject, standby:Boolean):JSONObject {
        val packet=request.optJSONObject("demo")
        val item=packet?.optString("id")?.takeIf { token.matches(it) }?.let { id ->
            val title=packet.optString("title").take(120).ifBlank { "互动演示" }
            val body=packet.optString("html")
            val large=packet.optBoolean("large") || body.length>320000
            LessonDemo(id,title,body.takeUnless { large || it.isBlank() },large)
        }
        val ticket=request.optString("openCheck").takeIf { standby && token.matches(it) }
        val action=receive(request.getString("owner"),item,ticket)
        val current=demo
        return JSONObject().apply {
            put("demoV1",true)
            if(action!=null) put("openCheck",action)
            if(current!=null && !current.large) {
                if(current.html!=null) put("demoAck",current.id)
                else if(viewing) put("needDemo",current.id)
            }
        }
    }
    private companion object { val token=Regex("[a-f0-9-]{36}") }
}

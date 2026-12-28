package local.learnharness.pad

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import java.security.MessageDigest
import java.util.UUID
import org.json.JSONObject

internal enum class CoursePage { HOME, LIBRARY, START, LIVE, RECORD, ACCESS }
internal data class StudyPoint(val folder:String,val key:String,val name:String)

internal fun JSONObject.entriesOf(key:String)=optJSONArray(key)?.let { a ->
    List(a.length()) { a.getJSONObject(it) }
}.orEmpty()

internal fun courseCode(proof:String)=MessageDigest.getInstance("SHA-256").digest(proof.toByteArray())
    .take(3).joinToString("") { "%02X".format(it) }

// The command body lives only until the first reply. After a lost packet or
// process restart we ask about its receipt, never repeat a chargeable action.
internal class StudyOutbox<T:Any> {
    private var body:Pair<String,T>?=null
    fun enqueue(nonce:String,item:T) {
        check(body==null)
        body=nonce to item
    }
    fun take(nonce:String):T? {
        val old=body
        body=null
        return old?.takeIf { it.first==nonce }?.second
    }
    fun reset(){ body=null }
}

internal class RemoteStudy(context:Context) {
    private val prefs=context.getSharedPreferences("independent-study",Context.MODE_PRIVATE)
    private val main=Handler(Looper.getMainLooper())
    private val outbox=StudyOutbox<JSONObject>()
    private var binding=prefs.getString("binding","").orEmpty()
    private var proof=prefs.getString("proof","").orEmpty()
    private var candidate=""
    private var candidateId=""
    private var session=""
    private var digest=""
    private var pending=prefs.getString("receipt","").orEmpty()
    // A distinct receipt for the answer. This contains neither a click
    // nor the answer and can never be sent to the submit endpoint.
    private var paper by mutableStateOf(prefs.getString("paper",null)?.let { runCatching { JSONObject(it) }.getOrNull() })
    private var verify by mutableStateOf(paper!=null)
    val verifying get()=paper?.optString("course")?.takeIf {verify}
    val recovered get()=data.optJSONObject("handIn")?.takeIf { row ->
        val note=paper ?: return@takeIf false
        listOf("course","key","id","version","count").all {row.optString(it)==note.optString(it)} &&
            row.optString("state")=="accepted"
    }
    fun track(course:String,attempt:HandIn) {
        if(current?.optString("id")!=course || attempt.state!="pending")return
        val row=JSONObject().put("course",course).put("id",attempt.id).put("key",attempt.page)
            .put("version",attempt.version).put("count",attempt.count)
        prefs.edit().putString("paper",row.toString()).apply()
        paper=row;verify=false
    }
    fun reviewed(key:String?=null) {
        if(paper==null || key!=null && paper?.optString("key")!=key)return
        prefs.edit().remove("paper").apply()
        paper=null;verify=false
    }
    private var requested=""
    private var requestCourse=""
    private var sentAt=0L
    private var wasOnline by mutableStateOf(false)
    private var switchTo=""
    private var previousKey=""
    private var lastKey=""
    var station by mutableStateOf(prefs.getString("station","").orEmpty())
        private set
    var code by mutableStateOf(if(proof.isBlank())"" else courseCode(proof))
        private set
    var offer by mutableStateOf("")
        private set
    var trusted by mutableStateOf(proof.isNotBlank())
        private set
    var online by mutableStateOf(false)
        private set
    var waiting by mutableStateOf(false)
        private set
    var notice by mutableStateOf(if(pending.isBlank())"" else "正在核对上次操作，不会自动重发")
        private set
    var data by mutableStateOf(JSONObject())
        private set
    val current get()=data.optJSONObject("active")
    var previousCourse by mutableStateOf("")
        private set
    val recent get()=current ?: data.optJSONObject("recent")
    val busy get()=waiting || data.optBoolean("working")
    var page by mutableStateOf<CoursePage?>(null)
    var course by mutableStateOf("")
    var item by mutableStateOf("")
    var search by mutableStateOf("")
    var folder by mutableStateOf<String?>(null)
    var unfinished by mutableStateOf(false)
    var offset by mutableIntStateOf(0)
    var historyStart by mutableIntStateOf(0)
    var mode by mutableStateOf(prefs.getString("mode","teach").orEmpty())
    var count by mutableIntStateOf(prefs.getInt("count",3))
    var target by mutableStateOf(prefs.getString("folder","").orEmpty())
    var browsingPoints by mutableStateOf(false)
    var pointFilter by mutableStateOf("")
    var pointStart by mutableIntStateOf(0)
    var point by mutableStateOf<StudyPoint?>(null)
        private set
    fun pickPoint(next:StudyPoint?=null) {
        point=next
        browsingPoints=false
        pointFilter=""
        pointStart=0
    }
    var topic by mutableStateOf("")
    // A draft is never transferred along with the selected course. Retain it
    // only in memory, for this authorization, until the matching receipt.
    private val drafts=mutableStateMapOf<String,String>()
    var instruction:String
        get()=drafts[current?.optString("id").orEmpty()].orEmpty()
        set(value) {
            val id=current?.optString("id") ?: return
            if(value.isEmpty())drafts.remove(id) else drafts[id]=value
        }
    val status get()=when {
        offer.isNotBlank() -> "收到电脑的独立学习授权请求"
        notice.startsWith("请在电脑核对") && !online -> "等待电脑确认编号"
        !trusted -> "首次使用请在电脑「设置 → 平板手写」授权"
        !online && !wasOnline -> "正在连接电脑 $station"
        !online -> "暂时联系不上电脑 $station，正在重连"
        busy -> "电脑正在处理，请稍候"
        data.optString("blocked")=="blocked" -> data.optString("hint")
        current?.optBoolean("busy")==true -> "正在生成讲解和题目"
        data.optString("hint").isNotBlank() -> data.optString("hint")
        else -> "已连接电脑 $station · 可以开始"
    }
    val ready get()=online && !busy && data.optString("blocked").isEmpty()
    val mayResume get()=online && !busy && data.optString("blocked")!="blocked"
    val queryTag get()=listOf(search.trim(),folder,unfinished,offset).hashCode()
    private val expire=Runnable {
        disconnected();wasOnline=true
        if(notice.startsWith("请在电脑核对"))notice="授权尚未完成，请在电脑核对编号或重新发起"
    }
    fun resume() { main.removeCallbacks(expire);main.postDelayed(expire,7000) }
    fun disconnected() {
        main.removeCallbacks(expire)
        verify=paper!=null
        online=false
        digest=""
        session=""
        outbox.reset()
        if(pending.isNotBlank())uncertain()
        if(candidate.isNotBlank()) { candidate="";offer="" }
    }
    fun allow() {
        if(candidate.isBlank())return
        reviewed()
        val secret=UUID.randomUUID().toString()
        binding=candidate
        proof=secret
        code=courseCode(proof)
        station=candidateId
        prefs.edit().putString("proof",proof).putString("binding",binding).putString("station",station)
            .remove("receipt").remove("declined").remove("revoked").remove("folder").apply()
        pending=""
        offer=""
        candidate=""
        trusted=true
        notice="请在电脑核对平板编号 $code 并开启"
        digest=""
        data=JSONObject()
        drafts.clear();previousCourse="";requestCourse=""
        search="";folder=null;course="";item="";target="";topic="";pickPoint()
        outbox.reset();waiting=false;requested="";switchTo="";lastKey=""
    }
    fun decline() {
        prefs.edit().putString("declined",candidate).remove("revoked").apply()
        candidate="";offer=""
    }
    fun revoke() {
        reviewed()
        if(proof.isNotBlank())prefs.edit().putString("declined",binding)
            .putString("revoked",proof).remove("proof").remove("binding").remove("station")
            .remove("folder").remove("receipt").apply()
        pending="";waiting=false;requested="";switchTo="";lastKey=""
        proof="";binding="";trusted=false
        data=JSONObject()
        drafts.clear();previousCourse="";requestCourse=""
        course="";item="";topic="";search="";folder=null;target="";pickPoint()
        code="";station=""
        disconnected()
        page=CoursePage.HOME
        notice="已关闭独立学习。原有配对和笔记权限不变"
    }
    private fun uncertain() {
        outbox.reset()
        waiting=false
        switchTo=""
        notice="结果还不能确认，请核对最近学习或本课记录。不会自动重发"
    }
    fun history(id:String) {
        course=id;item="";historyStart=0
        page=CoursePage.RECORD
    }
    fun show(view:CoursePage=CoursePage.HOME) {
        page=view
        if(!waiting && online && pending.isEmpty())notice=""
        if(view==CoursePage.LIBRARY)offset=0
        if(view!=CoursePage.START)browsingPoints=false
    }
    fun send(kind:String,row:JSONObject?=current,text:String="",exam:JSONObject?=null) {
        if(!online || busy || data.optString("nonce").isEmpty())return
        if(kind=="create" || kind=="request") {
            if(!ready || text.isBlank())return
            if(text.length>4000) { notice="学习要求请控制在 4000 字内";return }
        }
        val id=UUID.randomUUID().toString()
        val cmd=JSONObject().put("id",id).put("kind",kind).put("nonce",data.getString("nonce"))
            .put("expected",current?.optString("id").orEmpty())
            .put("idOfCourse",row?.optString("id")).put("version",row?.optLong("version"))
        if(kind=="create") {
            if((mode=="exam")!=(exam!=null))return
            if(exam==null)prefs.edit().putString("mode",mode).putInt("count",count).putString("folder",target).apply()
            cmd.put("mode",mode).put("folder",target)
            if(exam!=null)cmd.put("exam",exam)
            else point?.takeIf { it.folder==target }?.let { cmd.put("topic",it.key) }
        }
        if(text.isNotBlank())cmd.put("text",text.trim())
        prefs.edit().putString("receipt",id).apply()
        pending=id
        requested=kind
        requestCourse=row?.optString("id").orEmpty()
        previousKey=if(kind=="request")lastKey else ""
        switchTo=""
        waiting=true
        notice=""
        sentAt=android.os.SystemClock.elapsedRealtime()
        outbox.enqueue(cmd.getString("nonce"),cmd)
    }
    private fun receipt() {
        if(pending.isEmpty())return
        val r=data.optJSONObject("receipt")
        if(r?.optString("id")!=pending || data.optBoolean("working")) {
            if(android.os.SystemClock.elapsedRealtime()-sentAt>12000)uncertain()
            return
        }
        pending=""
        prefs.edit().remove("receipt").apply()
        waiting=false
        notice=r.optString("message").takeUnless { it==data.optString("hint") }.orEmpty()
        when(r.optString("state")) {
            "started","opened" -> {
                if(requested=="create"){topic="";pickPoint()}
                if(requested=="request")drafts.remove(requestCourse)
                if(page!=null && requested.isNotBlank()) {
                    page=CoursePage.LIVE
                    switchTo=current?.optString("id").orEmpty()
                }
            }
            "paused","ended" -> {
                if(requested=="end")drafts.remove(requestCourse)
                previousCourse="";switchTo=""
                if(page!=null)page=CoursePage.HOME
            }
        }
        requested=""
    }
    fun valid(request:JSONObject,via:String):Boolean {
        val ticket=request.optJSONObject("course") ?: return true
        return trusted && online && ticket.optString("id")==current?.optString("id") &&
            binding=="$via/${request.optString("station")}/${ticket.optString("pass")}"
    }
    fun arrived(request:JSONObject) {
        val id=request.optJSONObject("course")?.optString("id") ?: return
        lastKey=request.optString("key")
        if(switchTo==id && lastKey.isNotEmpty() && lastKey!=previousKey && page==CoursePage.LIVE) {
            switchTo="";page=null
            notice=""
        }
    }
    private fun want()=JSONObject().put("receipt",pending).put("read",page==CoursePage.LIVE)
        .apply { if(verify)put("verify",paper) }
        .put("list",page==CoursePage.LIBRARY).put("newTask",page==CoursePage.START)
        .apply {if(page==CoursePage.START && mode=="exam")put("examFolder",target)}
        .apply {if(page==CoursePage.START && browsingPoints && target.isNotBlank())
            put("topicFolder",target).put("topicFilter",pointFilter.trim()).put("topicStart",pointStart)}
        .apply {if(page==CoursePage.LIBRARY)put("tag",queryTag).put("query",search.trim().take(80)).put("folder",folder)
            .put("pending",unfinished).put("offset",offset)}
        .put("record",if(page==CoursePage.RECORD)course else "")
        .put("item",if(page==CoursePage.RECORD)item else "").put("historyStart",historyStart)

    fun exchange(req:JSONObject,via:String):JSONObject {
        val host=UUID.fromString(req.getString("station")).toString()
        val pass=UUID.fromString(req.getString("pass")).toString()
        val route="$via/$host/$pass"
        val short=host.take(6).uppercase()
        val reply=JSONObject()
        if(req.optBoolean("withdraw")) {
            if(route==binding) {
                revoke()
                notice="电脑已关闭独立学习权限。原有配对、笔记和草稿保留。"
            } else if(route==candidate)decline()
            return reply
        }
        if(prefs.getString("declined","")==route) {
            return reply.put("revoke",true).put("proof",prefs.getString("revoked",""))
        }
        if(!trusted || route!=binding) {
            if(req.optBoolean("enroll") && !online) {
                candidate=route
                candidateId=short
                val roots=req.optInt("roots")
                val extra=if(req.optBoolean("unfiled"))"和未分类历史" else ""
                offer="电脑 $short 想允许本机新建课程、续学和使用教学模型，可能消耗额度。还可浏览选定的 $roots 个项目$extra。笔记同步权限不变。"
                main.removeCallbacks(expire);main.postDelayed(expire,6000)
            }
            return reply
        }
        main.removeCallbacks(expire);main.postDelayed(expire,6500)
        reply.put("proof",proof)
        if(req.optBoolean("hello"))return reply.put("want",want())
        if(!online && (notice.startsWith("请在电脑核对") || notice.startsWith("授权尚未完成")))notice=""
        val fresh=req.optJSONObject("data")
        if(fresh!=null) {
            val previous=current?.optString("id")
            if(previous!=null && fresh.optJSONObject("active")==null) {
                previousCourse=previous
                switchTo=""
                if(pending.isEmpty())notice=""
            }
            data=fresh
            digest=req.getString("revision")
        } else if(digest.isEmpty() || digest!=req.optString("revision"))return reply
        online=true;wasOnline=true
        val viewer=req.getString("owner")
        if(session.isNotEmpty() && viewer!=session) {
            verify=paper!=null;outbox.reset();if(pending.isNotEmpty())uncertain()
        }
        session=viewer
        receipt()
        val cmd=outbox.take(data.optString("nonce"))
        return reply.put("revision",digest).put("want",want()).put("cmd",cmd)
    }
}

package local.learnharness.pad

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.net.LocalServerSocket
import android.net.LocalSocket
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import androidx.compose.runtime.*
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.math.*

// Same paper coordinates as desktop's figureBox. The viewport never changes the image or the ink.
internal class QuestionFigure(val id: String, private val bitmap: Bitmap, val bytes: ByteArray) {
    private val scale = min(480f / bitmap.width, 360f / bitmap.height)
    val rect = RectF(24f,24f,24f+scale*bitmap.width,24f+scale*bitmap.height)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    fun draw(canvas: Canvas) = canvas.drawBitmap(bitmap,null,rect,paint)

    companion object {
        // Decode off the input thread and check dimensions before allocating pixels.
        fun decode(request: JSONObject): QuestionFigure? {
            if (!request.has("figure")) return null
            val bytes = Base64.decode(request.getString("figure"),Base64.NO_WRAP)
            return decode(request.getString("figureId"),bytes)
        }
        fun decode(id: String, bytes: ByteArray): QuestionFigure {
            require(bytes.size in 1..750_000 && id.matches(Regex("[0-9a-f]{64}")))
            val hash = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
            require(hash == id)
            val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,opts)
            require(opts.outWidth in 1..1600 && opts.outHeight in 1..1600)
            return QuestionFigure(id,requireNotNull(BitmapFactory.decodeByteArray(bytes,0,bytes.size)),bytes)
        }
    }
}

internal fun RoleCounts.json() = JSONObject().put("draft",draft).put("final",final).put("discarded",discarded)

internal data class PageSnapshot(val key: String, val version: String, val count: Int, val strokes: Map<Long,Line>?,
                                 val figure: QuestionFigure?, val roles: RoleCounts, val tap: JSONObject? = null,
                                 val feedbackRevision: String? = null, val advance: String? = null,
                                 val ask: JSONObject? = null, val write:JSONObject?=null, val background:Boolean=false, val retry:Int=0,
                                 val checkId:String?=null) {
    fun header(): JSONObject = JSONObject().put("key",key).put("version",version).put("count",count)
        .put("figureId",figure?.id.orEmpty()).put("roles",roles.json()).put("tap",tap)
        .put("write",write).put("checkId",checkId).put("background",background).put("retry",retry).put("feedbackRevision",feedbackRevision).put("advance",advance).put("ask",ask)
    // Frozen immutable strokes, never the current viewport, selection or tool overlays.
    fun encode(submit: Boolean, notebook: Boolean = false): JSONObject {
        val result = header()
        val lines = strokes?.values.orEmpty()
        if (lines.isEmpty() && (!notebook || figure == null)) return result
        if (submit) return result.put("png",solutionSheet(lines,figure,roles))
        val boxes = lines.mapNotNull { it.bounds }
        val rect = figure?.rect
        val left = min(boxes.minOfOrNull { it.xMin } ?: Float.MAX_VALUE,rect?.left ?: Float.MAX_VALUE) - 16f
        val top = min(boxes.minOfOrNull { it.yMin } ?: Float.MAX_VALUE,rect?.top ?: Float.MAX_VALUE) - 16f
        val w = max(boxes.maxOfOrNull { it.xMax } ?: -Float.MAX_VALUE,rect?.right ?: -Float.MAX_VALUE) + 16f - left
        val h = max(boxes.maxOfOrNull { it.yMax } ?: -Float.MAX_VALUE,rect?.bottom ?: -Float.MAX_VALUE) + 16f - top
        val scale = min(3f,2400f/max(w,h))
        check(notebook || scale >= .12f) { "笔迹间距过大，请把分散的笔迹移近后再提交" }
        val image = Bitmap.createBitmap(ceil(w*scale).toInt(),ceil(h*scale).toInt(),Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(image)
            canvas.drawColor(Color.WHITE)
            val transform = Matrix().apply { setScale(scale,scale); postTranslate(-left*scale,-top*scale) }
            canvas.concat(transform)
            figure?.draw(canvas)
            val renderer = CanvasStrokeRenderer.create()
            for (line in lines) renderer.draw(canvas,line.displayStroke,transform)
            val bytes = ByteArrayOutputStream()
            check(image.compress(Bitmap.CompressFormat.PNG,100,bytes))
            // Reserve room in the relay frame for the question, feedback and index.
            // Keep the whole sheet in view even for noisy, photo-heavy notes.
            if (notebook && bytes.size() > 3_600_000) {
                val ratio = 880f / max(image.width,image.height)
                val small = Bitmap.createScaledBitmap(image,max(1,(image.width*ratio).toInt()),
                    max(1,(image.height*ratio).toInt()),true)
                try {
                    bytes.reset()
                    check(small.compress(Bitmap.CompressFormat.PNG,100,bytes))
                } finally { small.recycle() }
            }
            check(bytes.size() <= 4_000_000) { "手写稿过大，请精简后再提交" }
            return result.put("png",Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP))
        } finally { image.recycle() }
    }
}

private val SELECTED_LETTERS=Regex("[A-Z](?:、[A-Z]){0,25}")

internal class PadLink(private val board: InkBoard) {
    val study=RemoteStudy(board.context.applicationContext)
    private val main = Handler(Looper.getMainLooper())
    private val epoch = UUID.randomUUID().toString()
    private val idleBook=IdleBook()
    private val ticket = File(board.context.filesDir,"pad-link")
    private var owner = ""
    private var declined = ""
    private var resumed = false
    private var page = ""
    private var socket: LocalServerSocket? = null
    var prompt by mutableStateOf("")
        private set
    var printed by mutableStateOf(PaperQuestion())
        private set
    var project by mutableStateOf("")
        private set
    var connected by mutableStateOf(false)
        private set
    val desk get()=board.desk
    val questionKey get()=page
    val written=WrittenAnswer(desk.prefs)
    val lesson=Lesson()
    val handIns=HandIns(desk.prefs)
    val checking get()=answers.uncertain || written.uncertain
    fun cancelQueuedSubmission() { answers.cancelQueued(); written.cancelQueued() }
    val submissionLabel:String get()=when {
        answers.accepted -> handIns.current?.takeIf { it.state=="accepted" }?.let {
            "已提交 · ${it.count} 笔"
        } ?: "已提交"
        (checking || handIns.waiting) && !connected -> "提交结果待确认 · 重连后自动核对"
        handIns.waiting && handIns.inFlight -> "正在提交本题…"
        checking -> "提交结果待确认 · 请先核对电脑作答记录，勿重复提交"
        !handIns.waiting && (answers.pending==AnswerControl.SUBMIT || written.pending) &&
            board.saveLabel!="已存本机" -> "正在保存最后一笔，随后提交…"
        handIns.waiting || answers.pending==AnswerControl.SUBMIT || written.pending -> "正在提交本题…"
        handIns.refused || answers.notSent || written.notSent -> "本次未提交 · 请核对后重试"
        else -> ""
    }
    private fun resolve(request:JSONObject,immediate:Boolean) {
        val result=request.optJSONObject("result")
        when(handIns.receive(page,result,immediate)) {
            "accepted" -> { answers.confirm(); written.confirm() }
            "unsent" -> { study.reviewed(page); answers.reset(); written.confirm() }
            null -> if(immediate && result==null && !handIns.supported) {
                answers.confirm(); written.confirm()
            }
        }
    }
    var acknowledged by mutableStateOf("")
    private var selected by mutableStateOf("")
    fun answerSummary()=if(answers.choices!=null) selected else written.text.ifBlank { selected }
    val answers = AnswerControl()
    val recall = ChoiceRecall(desk.prefs)
    val confidence = ConfidenceControl()
    val feedback = FeedbackState()
    val quotes = ReaderQuotes()
    var supportsQuotes by mutableStateOf(false)
        private set
    var supportsMixed by mutableStateOf(false)
        private set
    var askToken by mutableStateOf("")
        private set
    var standby by mutableStateOf(false)
        private set
    var hostVersion by mutableStateOf("")
        private set
    private var contact=""
    private val expire=Runnable { forgetContact(expired=true) }
    private fun forgetContact(expired:Boolean=false) {
        main.removeCallbacks(expire)
        contact=""
        if(expired) lesson.disconnected() else lesson.clear()
        idleBook.reset()
        standby=false
        hostVersion=""
        wireless.access.clear()
    }
    private fun identify(request:JSONObject,remote:Boolean,client:String):Boolean {
        contact=client
        standby=request.optString("op")=="standby"
        hostVersion=request.optString("hostVersion").takeIf { it.matches(Regex("[0-9.]{1,12}")) }.orEmpty()
        main.removeCallbacks(expire)
        main.postDelayed(expire,if(request.optString("op")=="notes") 46000L else 6500L)
        return wireless.identify(remote,request.optString("station"),client)
    }
    private fun lost() {
        if(connected)forgetContact(expired=true)
        connected = false
        quotes.chat.disconnected()
        written.lost()
        answers.cancel()
        recall.cancel()
        confidence.reset()
        feedback.cancel()
    }
    private val offline = Runnable { lost(); wireless.live.stop() }
    private fun heartbeat() {
        main.removeCallbacks(offline)
        main.postDelayed(offline,3500)
    }
    val wireless by lazy { WirelessLink(board.context.applicationContext, ::exchange) {
        if (transport == "无线") lost()
    } }
    var transport by mutableStateOf("USB")
        private set

    fun version(revision: Long) = "$epoch-$revision"

    fun resume() {
        resumed = true
        study.resume()
        wireless.resume()
        if (socket != null) return
        // Random abstract socket, limited to the USB debugging shell.
        // the paired USB host reads the ticket using adb run-as.
        val secret = UUID.randomUUID().toString()
        val server = LocalServerSocket("lhpad-$secret")
        socket = server
        ticket.writeText(secret)
        thread(name = "PadUSB", isDaemon = true) {
            while (true) {
                val client = runCatching { server.accept() }.getOrNull() ?: break
                runCatching { client.use { serve(it,secret) } }
                    .onFailure { Log.d("PadUSB","USB connection ended: ${it.javaClass.simpleName}") }
            }
        }
    }

    fun pause() { resumed = false; study.disconnected(); lost(); forgetContact(); wireless.pause() }
    fun close() {
        pause()
        idleBook.close()
        main.removeCallbacks(offline)
        runCatching { socket?.close() }
        socket = null
    }

    fun leave(keepContact:Boolean=false): Boolean {
        if (!board.returnToPaper()) return false
        if(!keepContact)forgetContact()
        main.removeCallbacks(offline)
        wireless.live.stop()
        declined = if(keepContact) "" else owner
        askToken = ""
        quotes.clear()
        answers.reset(); confidence.reset()
        recall.open()
        handIns.reset()
        written.reset()
        selected=""
        board.previous=null
        desk.side=null
        feedback.reset()
        owner = ""
        prompt = ""
        printed = PaperQuestion()
        project = ""
        page = ""
        connected = false
        return true
    }

    val hasFigure get() = board.figure != null
    fun locateFigure() = board.locateFigure()

    private fun handle(request: JSONObject, remote: Boolean, decoded: QuestionFigure?): PageSnapshot? {
        check(resumed) { "请在平板上打开 Learn Harness Pad" }
        val client = UUID.fromString(request.getString("owner")).toString()
        val op = request.getString("op")
        if(request.has("course"))check(study.valid(request,wireless.studyRoute(remote))) { "请先核对本课授权" }
        // Exiting must also stop standby probes and background notebook transfers.
        check(op=="end" || client!=declined) { "平板已退出，请关闭侧栏后重新连接" }
        if (op=="standby" || op=="access" || op=="notes") {
            check(!connected || owner == client) { "请先退出另一台电脑的联动" }
            check(board.correction==null) { "请先从订正副本返回本题" }
            // The desktop can reopen a panel with a fresh owner after a
            // disconnect. Never show its lesson on the old, offline answer.
            if(op=="standby" && owner.isNotEmpty()) check(leave(keepContact=true)) { "请抬笔并等待保存" }
            idleBook.reset()
            val allowed=identify(request,remote,client)
            if(op!="notes" || request.optBoolean("probe"))return null
            check(allowed) { "仅做题 · 请在平板允许同步项目笔记" }
            if(request.optBoolean("background")) check(owner==client && page.isNotEmpty()) { "本题联动已结束" }
            else if (owner.isNotEmpty()) check(leave(keepContact=true)) { "请抬笔并等待保存" }
            board.notebook.receive(request.optJSONArray("projects"))
            return null
        }
        if (op == "end") {
            if (owner == client) check(leave()) { "请抬笔后退出" }
            if (contact == client) forgetContact()
            return null
        }
        val key = request.getString("key")
        val figureId = request.optString("figureId")
        require(key.matches(Regex("[0-9a-f]{64}")))
        if (op == "receipt") {
            if (client == owner && page == key) {
                if(connected)heartbeat()
                resolve(request,true)
            }
            return null
        }
        if(board.correction!=null)
            check(op=="sync" && page==key && owner==client) { "平板正在订正笔记，请先返回本题" }
        if (op == "sync") {
            check(!connected || owner == client) { "平板正在连接另一道题，请先退出" }
            val text = if (remote && page == key && owner == client && !request.has("prompt"))
                prompt else request.getString("prompt")
            require(text.isNotBlank() && text.length <= 16000)
            val figure = if (figureId.isEmpty()) null else decoded ?: board.figure?.takeIf { it.id == figureId }
            check(figure?.id.orEmpty() == figureId) { "请重新同步题图" }
            check(board.switchPage(key) && board.setFigure(figure)) { "请抬笔、关闭弹窗并等待保存" }
            if(identify(request,remote,client)) {
                board.notebook.receive(request.optJSONArray("projects"))
                if (page != key || request.has("project")) project = request.optString("project")
            } else project=if(request.has("course"))board.notebook.studyProject(study.current) else ""
            if (remote) wireless.watch(request) else wireless.live.stop()
            if (page != key || owner != client || text != prompt) {
                val grant = request.optJSONObject("course")?.optString("pass").orEmpty()
                recall.open(if (grant.isEmpty()) "" else Pick.page(grant,key,text,figureId))
                val rows=request.optJSONArray("rows")?.takeIf { it.length() in 1..26 }
                    ?.let { a -> List(a.length()) { a.optInt(it,-1) } }.orEmpty()
                printed=PaperQuestion.read(text,rows)
                idleBook.reset()
                answers.reset(); confidence.reset()
                written.reset()
                handIns.open(key)
                if(handIns.waiting) answers.uncertain=true
                if(handIns.current?.state=="accepted") answers.confirm()
                selected=""
                desk.loadHistory(key)
                desk.side=null
                quotes.clear()
                board.endCapture()
            }
            if (owner != client) feedback.reset() else if (page != key) feedback.switchPage()
            owner = client
            page = key
            prompt = text
            study.arrived(request)
        } else {
            check(op == "read" && client == owner && page == key) { "平板题目不匹配，请重新同步" }
            check(board.figure?.id.orEmpty() == figureId) { "题图已更换，请重新同步" }
        }
        val frame = board.snapshot(key,request.optString("known"),
            remote && op == "sync" && request.optString("stream").isNotEmpty())
        if (op != "sync") return frame
        val offer = Choices.parse(request.optJSONObject("choices"))
        transport = if (remote) "无线" else "USB"
        connected = true
        heartbeat()
        handIns.supported=request.optBoolean("handIn")
        handIns.tick()
        resolve(request,false)
        val packet=request.optJSONObject("feedback")
        feedback.receive(packet)
        val ready = board.canSubmit()
        if(offer!=null) selected=offer.selected.sorted().joinToString("、") { ('A'+it).toString() }
        // On a cold reconnect the dock is already gone. Use the selection
        // confirmed in this review, not a stale draft or inferred correct answer.
        if(feedback.current!=null && packet!=null && packet.has("selected")) {
            packet.optString("selected").takeIf { it.matches(SELECTED_LETTERS) }?.let { selected=it }
        }
        acknowledged=request.optString("known")
        if(feedback.current!=null) { handIns.confirmed(); answers.confirm(); written.confirm() }
        val writing = request.optJSONObject("writing")
        val source = if (feedback.current != null || answers.accepted) null
            else request.optJSONObject("choices") ?: writing
        val token = source?.optString("token")
        val level = confidence.sync(token, source?.optInt("confidence",-1))
        val adjustment = level?.let { JSONObject().put("token",token).put("confidence",it) }
        val liveTap = answers.sync(offer,ready && adjustment==null && !handIns.waiting)?.let {
            JSONObject().put("token",requireNotNull(offer).token).put("index",it).put("version",frame.version).apply {
                if(it==AnswerControl.SUBMIT)handIns.issue(key,frame.version,frame.count,this)
            }
        }
        val restored = recall.sync(offer,confidence.value,feedback.current!=null || answers.accepted,
            request.has("course") && !handIns.waiting && !answers.uncertain &&
                answers.pending==null && confidence.pending==null)
        val tap = liveTap ?: restored
        val write = when {
            feedback.current!=null || answers.accepted || answers.uncertain -> null
            offer==null && adjustment!=null -> adjustment
            confidence.pending!=null -> null
            else -> written.sync(page,writing,frame.version,ready,
                frame.roles.draft>0 || frame.roles.final>0 || written.kind=="thinking" && frame.count>0)
        }
        if(write?.optBoolean("submit")==true)handIns.issue(key,frame.version,frame.count,write)
        if(request.has("course")) {
            if(tap?.has("attempt")==true || write?.has("attempt")==true)
                handIns.current?.let { study.track(request.getJSONObject("course").getString("id"),it) }
            if(feedback.current?.phase=="done")study.reviewed(key)
        }
        val ask = request.optJSONObject("ask")
        askToken = ask?.optString("token").orEmpty()
        supportsQuotes = ask?.optBoolean("quotes")==true
        supportsMixed = ask?.optBoolean("mixed")==true
        val idle=ready && !quotes.chat.busy && !handIns.waiting && !checking &&
            tap==null && adjustment==null && write==null && feedback.request==null &&
            frame.version==request.optString("known")
        return frame.copy(retry=desk.retry,write=write,background=idle,ask=quotes.chat.sync(ask),
            checkId=handIns.current?.takeIf { it.state=="pending" }?.id,
            tap = if (offer!=null && adjustment!=null) adjustment else tap,
            feedbackRevision = feedback.current?.revision, advance = if (ready) feedback.request else null)
    }

    private fun borrow(frame:PageSnapshot,request:JSONObject,epoch:Int,allowed:()->Boolean):JSONObject? {
        val data=request.optJSONObject("book") ?: run {
            if(frame.background && !request.optBoolean("bookHold"))idleBook.reset()
            return null
        }
        if(!frame.background || !allowed())return null
        val id=data.optString("id").take(36)
        val result=JSONObject().put("id",id)
        val session=request.getString("owner")
        return try {
            val part=BookPart(id,data.getInt("offset"),data.getInt("read"),data.getString("chunk"),data.getBoolean("last"))
            val reply=idleBook.step(part,"$epoch/$session/${frame.key}") { text,current ->
                val message=JSONObject(text)
                check(message.getString("op")=="notes" && message.optBoolean("background") &&
                    message.getString("owner")==session && allowed() && current())
                main.post {
                    if(allowed() && session==owner && frame.key==page) {
                        runCatching { board.notebook.receive(message.optJSONArray("projects")) }
                        if(message.has("project"))project=message.optString("project")
                    }
                }
                board.notebook.exchange(message) { current() && allowed() }.toString()
            }
            if(!allowed())return null
            result.put("next",reply.next).put("read",reply.read).put("chunk",reply.chunk).put("last",reply.last)
        } catch(_:Exception) {
            idleBook.reset()
            result.put("failed",true)
        }
    }

    private fun serve(client: LocalSocket, secret: String) {
        if (client.peerCredentials.uid != 2000) return
        client.soTimeout = 3000
        val reader = client.inputStream.bufferedReader()
        val data = StringBuilder()
        while (data.length <= 1_200_000) {
            val ch = reader.read()
            if (ch < 0) return
            if (ch == 10) break
            data.append(ch.toChar())
        }
        val request = JSONObject(data.toString())
        if (request.optString("ticket") != secret) return
        client.outputStream.write((exchange(request,null) { true }.toString()+"\n").toByteArray())
    }

    private fun exchange(request: JSONObject, delta: StrokeDelta?, active: () -> Boolean): JSONObject {
        // Discovery and the course browser never switch the paper, touch
        // note grants, start ink streaming, or take ownership of a question.
        if(request.optString("op")=="learn") {
            val call=FutureTask {
                check(active() && resumed)
                val reply=study.exchange(request,wireless.studyRoute(delta!=null))
                study.recovered?.takeIf {handIns.waiting && it.optString("key")==page}?.let {
                    resolve(JSONObject().put("result",it),false)
                }
                reply
            }
            main.post(call)
            return try { call.get(2200,TimeUnit.MILLISECONDS) }
                catch(_:Exception) { call.cancel(false);JSONObject().put("error","请打开平板学习") }
        }
        val decoded = try { QuestionFigure.decode(request) } catch (_: Exception) {
            return JSONObject().put("error","题图无效，请重新选择")
        }
        val task = FutureTask {
            check(active()) { "连接已关闭" }
            val frame=handle(request,delta != null,decoded)
            val op=request.optString("op")
            val lessonReply=if(op=="sync" || op=="standby") lesson.exchange(request,op=="standby") else null
            Triple(frame,wireless.access.generation,lessonReply)
        }
        main.post(task)
        return try {
            val (frame,epoch,lessonReply) = task.get(2500,TimeUnit.MILLISECONDS)
            val op=request.getString("op")
            fun allowed()=active() && wireless.access.allowed(epoch)
            if(op=="standby" || op=="access" || op=="notes" && request.optBoolean("probe"))
                return (lessonReply ?: JSONObject()).put("shareNotes",allowed()).put("ready",op=="standby")
            if(op=="notes") {
                val reply=board.notebook.exchange(request,::allowed)
                check(allowed()) { "已停止笔记同步" }
                return reply.put("resume",true)
            }
            if (frame == null) return JSONObject().put("ended",true)
            val result=if (delta != null && op=="sync") delta.encode(frame, request.optString("known"))
                else frame.encode(op=="read")
            if(op=="sync") {
                lessonReply?.keys()?.forEach { key -> result.put(key,lessonReply.get(key)) }
                if(!allowed())idleBook.reset()
                else result.put("book",borrow(frame,request,epoch,::allowed))
                result.put("shareNotes",allowed()).put("bookV1",true)
            }
            result
        } catch (e: Exception) {
            task.cancel(false)
            val cause = e.cause ?: e
            JSONObject().put("error", if (cause is IllegalStateException) cause.message ?: "请重新连接" else "手写稿同步失败，请重试")
        }
    }
}

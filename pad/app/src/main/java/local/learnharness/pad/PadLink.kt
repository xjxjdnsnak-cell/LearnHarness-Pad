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
                                 val ask: JSONObject? = null, val write:JSONObject?=null, val background:Boolean=false, val retry:Int=0) {
    fun header(): JSONObject = JSONObject().put("key",key).put("version",version).put("count",count)
        .put("figureId",figure?.id.orEmpty()).put("roles",roles.json()).put("tap",tap)
        .put("write",write).put("background",background).put("retry",retry).put("feedbackRevision",feedbackRevision).put("advance",advance).put("ask",ask)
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

internal class PadLink(private val board: InkBoard) {
    private val main = Handler(Looper.getMainLooper())
    private val epoch = UUID.randomUUID().toString()
    private val ticket = File(board.context.filesDir,"pad-link")
    private var owner = ""
    private var declined = ""
    private var resumed = false
    private var page = ""
    private var socket: LocalServerSocket? = null
    var prompt by mutableStateOf("")
        private set
    var project by mutableStateOf("")
        private set
    var connected by mutableStateOf(false)
        private set
    val desk get()=board.desk
    val questionKey get()=page
    val written=WrittenAnswer(desk.prefs)
    var acknowledged by mutableStateOf("")
    private var selected by mutableStateOf("")
    fun answerSummary()=if(answers.choices!=null) selected else written.text.ifBlank { selected }
    val answers = AnswerControl()
    val confidence = ConfidenceControl()
    val feedback = FeedbackState()
    val quotes = ReaderQuotes()
    var supportsQuotes by mutableStateOf(false)
        private set
    var supportsMixed by mutableStateOf(false)
        private set
    var askToken by mutableStateOf("")
        private set
    private fun lost() {
        connected = false
        quotes.chat.disconnected()
        written.lost()
        answers.cancel()
        confidence.reset()
        feedback.cancel()
    }
    private val offline = Runnable { lost(); wireless.live.stop() }
    val wireless by lazy { WirelessLink(board.context.applicationContext, ::exchange) {
        if (transport == "无线") lost()
    } }
    var transport by mutableStateOf("USB")
        private set

    fun version(revision: Long) = "$epoch-$revision"

    fun resume() {
        resumed = true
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

    fun pause() { resumed = false; lost(); wireless.pause() }
    fun close() {
        pause()
        main.removeCallbacks(offline)
        runCatching { socket?.close() }
        socket = null
    }

    fun leave(): Boolean {
        if (!board.returnToPaper()) return false
        wireless.live.stop()
        declined = owner
        askToken = ""
        quotes.clear()
        answers.reset(); confidence.reset()
        written.reset()
        selected=""
        board.previous=null
        desk.side=null
        feedback.reset()
        owner = ""
        prompt = ""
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
        if (op == "notes") {
            check(!connected || owner == client) { "请先退出另一台电脑的联动" }
            if(request.optBoolean("background")) check(owner==client && page.isNotEmpty()) { "本题联动已结束" }
            else if (owner.isNotEmpty()) check(leave()) { "请抬笔并等待保存" }
            board.notebook.receive(request.optJSONArray("projects"))
            return null
        }
        if (op == "end") {
            if (owner == client) check(leave()) { "请抬笔后退出" }
            return null
        }
        check(client != declined) { "平板已退出，请关闭侧栏后重新连接" }
        val key = request.getString("key")
        val figureId = request.optString("figureId")
        require(key.matches(Regex("[0-9a-f]{64}")))
        if (op == "receipt") {
            if (client == owner && page == key) { answers.confirm(); written.confirm() }
            return null
        }
        if (op == "sync") {
            check(!connected || owner == client) { "平板正在连接另一道题，请先退出" }
            val text = if (remote && page == key && owner == client && !request.has("prompt"))
                prompt else request.getString("prompt")
            require(text.isNotBlank() && text.length <= 16000)
            val figure = if (figureId.isEmpty()) null else decoded ?: board.figure?.takeIf { it.id == figureId }
            check(figure?.id.orEmpty() == figureId) { "请重新同步题图" }
            check(board.switchPage(key) && board.setFigure(figure)) { "请抬笔、关闭弹窗并等待保存" }
            board.notebook.receive(request.optJSONArray("projects"))
            if (page != key || request.has("project")) project = request.optString("project")
            if (remote) wireless.watch(request) else wireless.live.stop()
            if (page != key || owner != client || text != prompt) {
                answers.reset(); confidence.reset()
                written.reset()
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
        main.removeCallbacks(offline)
        main.postDelayed(offline,3500)
        feedback.receive(request.optJSONObject("feedback"))
        val ready = board.canSubmit()
        if(offer!=null) selected=offer.selected.sorted().joinToString("、") { ('A'+it).toString() }
        acknowledged=request.optString("known")
        if(feedback.current!=null) { answers.confirm(); written.confirm() }
        val writing = request.optJSONObject("writing")
        val source = if (feedback.current != null || answers.accepted) null
            else request.optJSONObject("choices") ?: writing
        val token = source?.optString("token")
        val level = confidence.sync(token, source?.optInt("confidence",-1))
        val adjustment = level?.let { JSONObject().put("token",token).put("confidence",it) }
        val tap = answers.sync(offer,ready)
        val write = when {
            feedback.current!=null || answers.accepted -> null
            offer==null && adjustment!=null -> adjustment
            confidence.pending!=null -> null
            else -> written.sync(page,writing,frame.version,ready)
        }
        val ask = request.optJSONObject("ask")
        askToken = ask?.optString("token").orEmpty()
        supportsQuotes = ask?.optBoolean("quotes")==true
        supportsMixed = ask?.optBoolean("mixed")==true
        return frame.copy(retry=desk.retry,write=write,background=ready && !quotes.chat.busy && tap==null && adjustment==null && write==null,ask=quotes.chat.sync(ask),
            tap = if (offer!=null && adjustment!=null) adjustment else tap?.let { JSONObject().put("token",requireNotNull(offer).token).put("index",it).put("version",frame.version) },
            feedbackRevision = feedback.current?.revision, advance = if (ready) feedback.request else null)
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
        val decoded = try { QuestionFigure.decode(request) } catch (_: Exception) {
            return JSONObject().put("error","题图无效，请重新选择")
        }
        val task = FutureTask {
            check(active()) { "连接已关闭" }
            handle(request,delta != null,decoded)
        }
        main.post(task)
        return try {
            val frame = task.get(2500,TimeUnit.MILLISECONDS)
            if (request.optString("op") == "notes") return board.notebook.exchange(request)
            if (frame == null) return JSONObject().put("ended",true)
            if (delta != null && request.getString("op") == "sync")
                delta.encode(frame, request.optString("known"))
            else frame.encode(request.getString("op")=="read")
        } catch (e: Exception) {
            task.cancel(false)
            val cause = e.cause ?: e
            JSONObject().put("error", if (cause is IllegalStateException) cause.message ?: "请重新连接" else "手写稿同步失败，请重试")
        }
    }
}

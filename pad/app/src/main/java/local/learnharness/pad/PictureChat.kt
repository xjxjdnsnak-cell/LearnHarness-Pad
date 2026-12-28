package local.learnharness.pad

import android.graphics.Bitmap
import android.util.Base64
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.json.JSONArray
import java.io.ByteArrayOutputStream
import java.util.UUID

// Bound one exchange even on the slow relay. Each offset acknowledges the
// exact prefix accepted by the desktop; a lost reply simply repeats a slice.
private const val CHUNK = 108000

private suspend fun CaptureSource.pack(): String = withContext(Dispatchers.Default) {
    val data = StringBuilder("[")
    for (i in 0..regions.size) {
        ensureActive()
        val bitmap = render(i).bitmap
        try {
            val bytes = ByteArrayOutputStream()
            fun encode(format: Bitmap.CompressFormat, quality: Int) {
                bytes.reset()
                check(bitmap.compress(format,quality,bytes))
            }
            encode(Bitmap.CompressFormat.PNG,100)
            if (bytes.size()>560000) encode(Bitmap.CompressFormat.JPEG,92)
            if (bytes.size()>560000) encode(Bitmap.CompressFormat.JPEG,76)
            check(bytes.size()<=600000)
            if (i>0) data.append(',')
            data.append('"').append(Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP)).append('"')
        } finally { bitmap.recycle() }
    }
    data.append(']').toString()
}

internal class PictureChat {
    private var kind = "images"
    private var desk:StudyDesk?=null
    private var key=""
    private var started=0L
    private var archived=""
    private var context=""
    private var trail=emptyList<QuestionPair>()
    private var restore=false
    private var anchor=""
    private fun archive() {
        if (id.isBlank() || archived==id+phase) return
        archived=id+phase
        val target=desk ?: return
        target.record(key,JSONObject().put("id",id).put("time",started).put("kind",kind)
            .put("bundle",bundle).put("phase",phase).put("refs",anchor).put("question",question)
            .put("page",key).put("parent",trail.lastOrNull()?.id.orEmpty())
            .put("answer",answer).put("error",error).put("context",context))
        if(!busy) target.loadHistory(key)
    }
    fun again(link:PadLink,page:String,turn:JSONObject,turns:List<JSONObject>,prompt:String) {
        if(busy || !link.connected || link.askToken.isEmpty() || prompt.isBlank() ||
            page!=link.questionKey || turn.optString("page",page)!=page) return
        reset()
        desk=link.desk
        key=link.questionKey
        started=System.currentTimeMillis()
        anchor=turn.optString("refs")
        question=prompt.take(1000)
        kind=turn.getString("kind")
        bundle=turn.getString("bundle")
        trail=questionTrail(page,turn.getString("id"),turns.map {
            QuestionPair(it.optString("id"),it.optString("page",page),it.optString("parent"),
                it.optString("question"),it.optString("answer"),it.optString("phase")=="done",
                it.optString("context"))
        })
        context=trail.firstOrNull()?.legacy.orEmpty().takeLast(16000)
        restore=true
        token=link.askToken
        id=UUID.randomUUID().toString()
        phase="upload"
        archive()
    }
    val quoting get() = kind=="quotes"
    var input by mutableStateOf("")
    var phase by mutableStateOf("")
        private set
    var error by mutableStateOf("")
        private set
    var answer by mutableStateOf("")
        private set
    var question by mutableStateOf("")
        private set
    var previous by mutableStateOf("")
        private set
    var reading by mutableStateOf(false)
    var showHistory by mutableStateOf(false)
    var percent by mutableIntStateOf(0)
        private set
    val busy get() = phase in listOf("packing","upload","waiting","streaming","stopping")
    private var group = UUID.randomUUID().toString()
    private var id = ""
    private var token = ""
    private var bundle = ""
    private var job: Job? = null

    fun reset(keepInput: Boolean=false) {
        if (busy) { phase="stopped"; archive() }
        context=""
        trail=emptyList()
        restore=false
        job?.cancel()
        group=UUID.randomUUID().toString()
        token=""
        id=""
        phase=""
        if (!keepInput) input=""
        question=""
        answer=""
        error=""
        previous=""
        bundle=""
        reading=false
        showHistory=false
    }

    fun send(scope: CoroutineScope, source: CaptureSource?, link: PadLink) {
        val offered=link.askToken
        if (busy || input.isBlank() || !link.connected || offered.isEmpty()) return
        if(key.isNotBlank() && key!=link.questionKey) reset(keepInput=true)
        desk=link.desk
        key=link.questionKey
        started=System.currentTimeMillis()
        val refs=link.quotes
        anchor=refs.items.mapNotNull { it.region?.box }.joinToString(";") { "${it.left},${it.top}" }
        if (refs.items.isEmpty() || refs.inkNumbers!=source?.numbers.orEmpty()) return
        kind=when {
            source==null -> "quotes"
            refs.mixed -> "mixed"
            else -> "images"
        }
        if (kind=="mixed" && !link.supportsMixed) return
        if (phase=="done") {
            val pair=QuestionPair(id,key,trail.lastOrNull()?.id.orEmpty(),question,answer,true,context)
            trail=questionTrail(key,id,trail+pair)
            previous=(previous+"\n\n**问** "+question+"\n\n"+answer).takeLast(24000)
        }
        restore=token!=offered
        question=input.trim()
        input=""
        error=""
        answer=""
        id=UUID.randomUUID().toString()
        token=offered
        percent=0
        reading=true
        if (quoting) {
            bundle=link.quotes.encode()
            phase="upload"
            archive()
            return
        }
        val order=if (kind=="mixed") refs.encode() else null
        phase="packing"
        job=scope.launch {
            try {
                if (bundle.isEmpty()) {
                    val images=requireNotNull(source).pack()
                    bundle=if (order==null) images else """{"items":$order,"images":$images}"""
                }
                ensureActive()
                if (!link.connected || token!=link.askToken) fail("连接已变化，请检查后重发")
                else { phase="upload"; archive() }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { fail("图片生成失败，请尝试缩小选区") }
        }
    }

    private fun fail(reason: String) {
        error=reason
        phase="error"
        archive()
    }

    fun stop(connected: Boolean) {
        job?.cancel()
        phase=if (connected && phase!="packing") "stopping" else "stopped"
    }

    fun disconnected() {
        if (phase=="stopping") phase="stopped"
        if (phase=="packing" || phase=="upload") {
            job?.cancel()
            fail("传输中断，请重连后确认是否已接收")
        }
    }

    fun sync(offer: JSONObject?): JSONObject? {
        if (id.isEmpty()) return null
        if (offer==null || offer.optString("token")!=token) {
            job?.cancel()
            if (busy) fail("电脑会话已更换，请重新发送")
            return null
        }
        val same=offer.optString("id")==id
        val packet=JSONObject().put("id",id).put("token",token).put("group",group)
        if (kind!="images") packet.put("kind",kind)
        if (phase=="packing") return if (offer.has("id"))
            packet.put("id",offer.getString("id")).put("seen",-1) else null
        if (phase=="stopping" || phase=="stopped") {
            phase="stopped"
            archive()
            return packet.put("stop",true)
        }
        val offset=if (same) offer.optInt("offset",0) else 0
        if (same && offer.optString("phase")!="upload") {
            phase=offer.getString("phase")
            error=offer.optString("error")
            if (offer.has("text")) answer=offer.getString("text")
            if(!busy) archive()
        }
        if (phase=="upload") {
            if (offset !in bundle.indices) { fail("图片传输进度异常"); return null }
            percent=100*offset/bundle.length
            var end=minOf(offset+CHUNK,bundle.length)
            if (end<bundle.length && bundle[end-1].isHighSurrogate()) end--
            if(offset==0 && restore && (trail.isNotEmpty() || context.isNotBlank())) {
                if(offer.optBoolean("dialogue")) {
                    packet.put("page",key).put("thread",JSONArray().apply {
                        trail.forEach { put(JSONObject().put("question",it.question).put("answer",it.answer)) }
                    })
                    if(context.isNotBlank()) packet.put("context",context)
                    end=minOf(end,30000)
                    if(end<bundle.length && bundle[end-1].isHighSurrogate()) end--
                } else {
                    packet.put("context",(context+trail.joinToString("\n") {
                        "\n问：${it.question}\n回答：${it.answer}"
                    }).takeLast(16000))
                }
            }
            packet.put("question",question).put("total",bundle.length).put("offset",offset)
                .put("chunk",bundle.substring(offset,end))
        } else if (!same || offer.optString("phase")=="upload") return null
        return packet.put("seen",answer.length).put("seenPhase",phase)
    }
}

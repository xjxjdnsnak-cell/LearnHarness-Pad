package local.learnharness.pad

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import androidx.compose.runtime.*
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

internal enum class Side(val title:String) {
    NOTES("查阅笔记"), HISTORY("本题追问"), PREVIEW("提交预览"), STATUS("保存与同步"), FEEDBACK("本题反馈")
}

internal class StudyDesk(context: Context) {
    private val root=File(context.filesDir,"study").apply { mkdirs() }
    val prefs=context.getSharedPreferences("study",Context.MODE_PRIVATE)
    private val main=Handler(Looper.getMainLooper())
    var side by mutableStateOf<Side?>(null)
    var selected by mutableStateOf("")
    var practiceUid=""
    var openedHit by mutableStateOf<Pair<String,NoteHit>?>(null)
    var help by mutableStateOf(false)
    var welcome by mutableStateOf(!prefs.getBoolean("skip",false))
    var width by mutableFloatStateOf(.32f)
    var retry by mutableIntStateOf(0)
    var flushEditor:()->Unit={}
    var error by mutableStateOf("")
    var revision by mutableIntStateOf(0)
    val drafts=mutableStateMapOf<String,String>()
    private fun editor(uid:String)=AtomicFile(File(root,"draft-$uid.json"))
    private fun persist(failure:()->Unit={},block:()->Unit) = writer.execute {
        runCatching(block).onFailure { main.post { error="本机写入失败，请检查剩余空间后重试"; failure() } }
    }
    init {
        persist {
            root.listFiles()?.filter { it.name.startsWith("draft-") && it.extension=="json" }?.forEach {
                val data=AtomicFile(it).readJson()
                val title=data.getJSONObject("editor").optString("title")
                main.post { drafts[data.getString("uid")]=title }
            }
        }
    }
    fun save(draft:NoteDraft,fields:JSONObject,failure:()->Unit={},close:(()->Unit)?=null) {
        persist(failure) {
            val file=editor(draft.note.uid)
            val data=if (file.baseFile.exists()) file.readJson() else draft.encode()
            file.writeJson(data.put("editor",fields))
            main.post {
                error=""
                drafts[draft.note.uid]=fields.optString("title")
                close?.invoke()
            }
        }
    }
    fun forget(uid:String) {
        drafts.remove(uid)
        persist { editor(uid).delete(); main.post { drafts.remove(uid) } }
    }
    fun resume(uid:String,open:(NoteDraft)->Unit) = persist {
        val draft=decodeDraft(editor(uid).readJson())
        main.post { open(draft) }
    }
    fun open(panel:Side) { side=if(side==panel) null else panel }
    private fun folder(page:String)=File(root,"asks-$page")
    fun record(key:String,turn:JSONObject) {
        if (key.length!=64) return
        persist {
            val dir=folder(key).apply { mkdirs() }
            val id=turn.getString("id")
            val file=AtomicFile(File(dir,"$id.json"))
            val bundle=turn.remove("bundle") as? String
            if(!bundle.isNullOrEmpty()) {
                val ref=AtomicFile(File(dir,"$id.ref"))
                if(!ref.baseFile.exists()) ref.writeJson(JSONObject().put("bundle",bundle))
            }
            file.writeJson(turn)
            main.post { revision++ }
        }
    }
    fun reference(key:String,id:String):String {
        val file=AtomicFile(File(folder(key),"$id.ref"))
        return runCatching { file.readJson().getString("bundle") }.getOrDefault("")
    }
    fun readTurns(key:String):List<JSONObject> = folder(key).listFiles().orEmpty()
        .filter { it.extension=="json" }.mapNotNull { runCatching { AtomicFile(it).readJson() }.getOrNull() }
        .sortedBy { it.optLong("time") }
    var history by mutableStateOf("")
    var historyKey by mutableStateOf("")
    private var positions=""
    fun historyText(key:String)=if(key==historyKey) history else ""
    fun historyPositions(key:String)=if(key==historyKey) positions else ""
    fun loadHistory(key:String) = readHistory(key) { text,refs ->
        historyKey=key;history=text;positions=refs
    }
    // Looking up an older exercise must not replace the live paper's cache.
    fun readHistory(key:String,done:(String,String)->Unit) {
        persist(failure={done("","")}) {
            val turns=readTurns(key)
            val text=turns.joinToString("\n\n") { it.markdown() }
            val refs=turns.map { it.optString("refs") }.filter(String::isNotBlank).joinToString(";")
            main.post { done(text,refs) }
        }
    }
    companion object { private val writer=Executors.newSingleThreadExecutor() }
}
internal fun JSONObject.markdown()="**问** "+optString("question")+"\n\n"+optString("answer")

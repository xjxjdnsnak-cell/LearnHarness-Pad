package local.learnharness.pad

import android.util.AtomicFile
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal fun JSONObject.bytes(name:String) = optString(name).takeIf { it.isNotEmpty() }?.let {
    Base64.decode(it,Base64.NO_WRAP)
}
internal fun ByteArray.b64() = Base64.encodeToString(this,Base64.NO_WRAP)

internal fun Map<Long,Line>.packLines() = JSONArray().also { list ->
    for ((id,line) in this) {
        val l=line.encode(id)
        list.put(JSONArray().put(id).put(l.pen).put(l.color).put(l.size.toDouble()).put(l.points.b64()).put(l.role))
    }
}
internal fun JSONArray.unpackLines() = (0 until length()).associate {
    val row=getJSONArray(it)
    val id=row.getLong(0)
    id to SavedLine(id,row.getString(1),row.getInt(2),row.getDouble(3).toFloat(),
        Base64.decode(row.getString(4),Base64.NO_WRAP),row.getString(5)).restore()
}
internal fun AtomicFile.writeJson(data:JSONObject) {
    val out=startWrite()
    try {
        out.write(data.toString().toByteArray())
        finishWrite(out)
    } catch (e:Exception) { failWrite(out); throw e }
}
internal fun AtomicFile.readJson()=JSONObject(String(readFully(),Charsets.UTF_8))

// One record per edit. Replay INSERT OR REPLACE and keyed deletes, never a relative count.
internal class InkJournal(private val root:File) {
    private val unsaved=mutableMapOf<String,ArrayDeque<Edit<Line>>>()
    private fun file(page:String) = AtomicFile(File(root,"pending-${page.ifEmpty { "paper" }}.json"))
    fun enqueue(page:String,change:Edit<Line>) {
        unsaved.getOrPut(page) { ArrayDeque() }.addLast(change)
    }
    fun drain(page:String,commit:(Edit<Line>)->Unit) {
        val log=file(page)
        if (log.baseFile.exists()) {
            val row=log.readJson()
            val removed=row.getJSONArray("removed")
            val old=(0 until removed.length()).map { removed.getLong(it) }
            val lines=row.getJSONArray("added").unpackLines()
            // Replay uses the actual loaded originals for the deletion keys.
            val prior=row.getJSONArray("prior").unpackLines()
            check(prior.keys.toSet()==old.toSet())
            commit(Edit(lines,prior))
            log.delete()
        }
        val backlog=unsaved[page] ?: return
        while (backlog.isNotEmpty()) {
            val edit=backlog.first()
            log.writeJson(JSONObject().put("added",edit.added.packLines())
                .put("removed",JSONArray(edit.removed.keys.toList())).put("prior",edit.removed.packLines()))
            backlog.removeFirst()
            commit(edit)
            log.delete()
        }
        unsaved.remove(page)
    }
}

internal fun Note.fieldsJson()=JSONObject().put("title",title).put("body",body).put("tags",tags)
    .put("project",project).put("version",version).put("favorite",favorite).put("trash",trash)

internal fun NoteDraft.encode():JSONObject {
    val out=JSONObject().put("uid",note.uid).put("base",note.fieldsJson()).put("ink",ink.packLines())
        .put("answer",answer).put("turns",turns).put("refs",refs).put("origin",origin)
    source?.let {
        out.put("prompt",it.prompt).put("feedback",it.feedback).put("figureId",it.imageId)
            .put("figure",it.image?.b64())
    }
    camera?.let { out.put("camera",JSONArray(listOf(it.scale,it.dx,it.dy))) }
    return out
}
internal fun decodeDraft(data:JSONObject):NoteDraft {
    val uid=data.getString("uid")
    val base=data.getJSONObject("base")
    val blank=base.getString("title").isBlank()
    if (blank) base.put("title","未命名")
    val n=base.asNote(uid)
    val src=if(data.has("prompt")) NoteSource(uid,data.getString("prompt"),data.getString("feedback"),
        data.optString("figureId").ifEmpty { null },data.bytes("figure")) else null
    val view=data.optJSONArray("camera")?.let { Camera(it.getDouble(0).toFloat(),it.getDouble(1).toFloat(),it.getDouble(2).toFloat()) }
    return NoteDraft(if(blank) n.copy(title="") else n,src,data.getJSONArray("ink").unpackLines(),view,
        data.optString("answer"),data.optString("turns"),data.getJSONObject("editor"),data.optString("refs"),data.optString("origin"))
}

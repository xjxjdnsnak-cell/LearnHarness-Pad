package local.learnharness.pad

import org.json.JSONObject
import java.util.UUID

internal const val BODY_LIMIT = 48000

internal fun JSONObject.asNote(uid: String): Note {
    val n = Note(uid=uid,title=getString("title"),project=getString("project"),tags=getString("tags"),
        body=getString("body"),favorite=getBoolean("favorite"),trash=getBoolean("trash"),
        version=optString("version"))
    require(n.title.isNotBlank() && n.title.length <= 100 && n.tags.length <= 180 &&
        n.body.length <= BODY_LIMIT && n.project.length <= 4096)
    return n
}

// Fold independent edits into both versions. A conflicting field stays with its author.
// Deleting while the other side edits also preserves a live version.
internal fun mergeNotes(current: Note, base: Note, incoming: Note): Pair<Note,Note?> {
    require(current.uid == base.uid && current.uid == incoming.uid)
    var conflict = false
    fun choose(local: String, old: String, remote: String, preferRemote: Boolean): String {
        if (local == old) return remote
        if (remote == old || local == remote) return local
        conflict = true
        return if (preferRemote) remote else local
    }
    val deleting = !base.trash && current.trash != incoming.trash && (
        (incoming.trash && current.version != base.version) ||
        (current.trash && (incoming.title != base.title || incoming.tags != base.tags ||
            incoming.body != base.body || incoming.project != base.project || incoming.favorite != base.favorite)))
    fun combine(remote: Boolean) = current.copy(
        title=choose(current.title,base.title,incoming.title,remote),
        tags=choose(current.tags,base.tags,incoming.tags,remote),
        project=choose(current.project,base.project,incoming.project,remote),
        body=choose(current.body,base.body,incoming.body,remote),
        favorite=if (incoming.favorite != base.favorite) incoming.favorite else current.favorite,
        trash=if (incoming.trash != base.trash) incoming.trash else current.trash
    )
    val merged = if (deleting) current else combine(false)
    if (!conflict && !deleting) return merged to null
    val other = if (deleting) incoming.copy(count=current.count) else combine(true)
    return merged to other.copy(uid="note-"+UUID.randomUUID(),lastDesktop="",
        title="冲突副本 · "+other.title.take(93)).changed()
}

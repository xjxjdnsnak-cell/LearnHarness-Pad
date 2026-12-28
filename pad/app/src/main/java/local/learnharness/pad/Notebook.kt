package local.learnharness.pad

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.runtime.*
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

internal data class Project(val id: String, val name: String)
internal val unfiled = Project("", "未分类")
internal fun List<Project>.resolve(id: String) = firstOrNull { it.id == id } ?: unfiled

@Entity
internal data class Note(
    @PrimaryKey val uid: String = "note-" + UUID.randomUUID(),
    val title: String, val project: String, val tags: String = "",
    val favorite: Boolean = false, val trash: Boolean = false,
    @ColumnInfo(defaultValue = "''") val body: String = "",
    @ColumnInfo(defaultValue = "''") val lastDesktop: String = "",
    val modified: Long = System.currentTimeMillis(), val count: Int = 0,
    val version: String = UUID.randomUUID().toString()
) {
    fun changed() = copy(modified = System.currentTimeMillis(), version = UUID.randomUUID().toString())
    fun matches(query: String, folder: Project) = query.trim().split(Regex("\\s+")).all {
        title.contains(it,true) || tags.contains(it,true) || folder.name.contains(it,true) || body.contains(it,true)
    }
}

@Entity
internal class NoteSource(@PrimaryKey val uid: String, val prompt: String, val feedback: String,
                          val imageId: String?, val image: ByteArray?) {
    fun figure() = image?.let { QuestionFigure.decode(checkNotNull(imageId),it) }
}

@Entity(primaryKeys = ["uid","id"])
internal class NoteInk(val uid: String, @Embedded val line: SavedLine)

@Entity internal data class NoteExtra(@PrimaryKey val uid:String,val created:Long,val parent:String="",val confirmed:String="")
@Dao
internal interface NoteDao {
    @Query("SELECT * FROM NoteExtra") fun extras():List<NoteExtra>
    @Query("SELECT * FROM NoteExtra WHERE uid=:uid") fun extra(uid:String):NoteExtra?
    @Insert(onConflict=OnConflictStrategy.REPLACE) fun extra(value:NoteExtra)
    @Query("SELECT * FROM Note ORDER BY modified DESC") fun list(): List<Note>
    @Query("SELECT * FROM Note WHERE uid=:uid") fun find(uid: String): Note
    @Query("SELECT * FROM Note WHERE uid=:uid") fun lookup(uid: String): Note?
    @Query("SELECT * FROM NoteSource WHERE uid=:uid") fun source(uid: String): NoteSource
    @Query("SELECT s.uid,s.prompt,s.feedback FROM NoteSource s JOIN Note n ON s.uid=n.uid WHERE n.trash=:trash")
    fun searchText(trash:Boolean):List<NoteText>
    @Query("SELECT COUNT(*) FROM NoteInk WHERE uid=:uid") fun count(uid:String):Int
    @Query("SELECT * FROM NoteInk WHERE uid=:uid ORDER BY id") fun ink(uid: String): List<NoteInk>
    @Insert fun create(note: Note)
    @Insert fun attach(source: NoteSource)
    @Update fun update(note: Note)
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun put(lines: List<NoteInk>)
    @Query("DELETE FROM NoteInk WHERE uid=:uid AND id IN (:ids)") fun remove(uid: String, ids: List<Long>)
}

private val addBody = object : Migration(1,2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE Note ADD COLUMN body TEXT NOT NULL DEFAULT ''")
        db.execSQL("ALTER TABLE Note ADD COLUMN lastDesktop TEXT NOT NULL DEFAULT ''")
    }
}

private val addTracking=object:Migration(2,3) {
    override fun migrate(db:SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS NoteExtra (uid TEXT NOT NULL PRIMARY KEY, created INTEGER NOT NULL, parent TEXT NOT NULL, confirmed TEXT NOT NULL)")
        db.execSQL("INSERT OR IGNORE INTO NoteExtra SELECT uid,modified,'','' FROM Note")
    }
}
@Database(entities = [Note::class, NoteSource::class, NoteInk::class, NoteExtra::class], version = 3, exportSchema = false)
internal abstract class NoteDatabase : RoomDatabase() {
    abstract fun notes(): NoteDao
}

internal class Notebook(context: Context, private val queue: ExecutorService) {
    private val db = Room.databaseBuilder(context,NoteDatabase::class.java,"notebook.db").addMigrations(addBody,addTracking).build()
    private val dao = db.notes()
    private val main = Handler(Looper.getMainLooper())
    private val prefs = context.getSharedPreferences("notebook",Context.MODE_PRIVATE)
    var items by mutableStateOf(emptyList<Note>())
        private set
    var meta by mutableStateOf<Map<String,NoteExtra>>(emptyMap())
        private set
    val conflicts get()=meta.values.filter { it.parent.isNotBlank() && items.any { n-> n.uid==it.uid } }
    val waiting get()=items.count { meta[it.uid]?.confirmed!=it.version }
    var lastSync by mutableLongStateOf(0)
        private set
    var error by mutableStateOf("")
        private set
    var projects by mutableStateOf(parse(prefs.getString("projects",null)?.let(::JSONArray) ?: JSONArray()))
        private set

    init { queue.execute { runCatching { refresh() }.onFailure { main.post { error = "笔记库读取失败，请重新打开应用" } } } }

    private fun parse(list: JSONArray) = List(list.length()) { i ->
        val row = list.getJSONObject(i)
        Project(row.getString("id"),row.getString("name"))
    }

    fun receive(list: JSONArray?) {
        if (list == null) return
        val next = parse(list)
        if (next != projects) {
            projects = next
            prefs.edit().putString("projects",list.toString()).apply()
        }
    }
    // Local filing needs a project label, not permission to send the library.
    // Keep unrelated projects (including ones from an earlier note sync).
    fun studyProject(row:JSONObject?):String {
        val id=row?.optString("root").orEmpty()
        val name=row?.optString("rootName").orEmpty().take(120)
        if(!id.matches(Regex("[a-zA-Z0-9_-]{1,128}")) || name.isBlank())return ""
        if(projects.none { it.id==id && it.name==name }) {
            projects=projects.filterNot { it.id==id }+Project(id,name)
            val labels=JSONArray()
            projects.forEach { labels.put(JSONObject().put("id",it.id).put("name",it.name)) }
            prefs.edit().putString("projects",labels.toString()).apply()
        }
        return id
    }

    private fun refresh() {
        val snapshot = dao.list()
        val extra=dao.extras().associateBy { it.uid }
        main.post { items = snapshot; meta=extra }
    }

    private fun mutate(done: (Boolean) -> Unit, action: () -> Unit) = queue.execute {
        val result = runCatching { db.runInTransaction { action() }; refresh() }
        main.post {
            error = if (result.isSuccess) "" else if(result.exceptionOrNull() is IllegalStateException) "笔记已更新，请重新打开对比" else "笔记未保存，请检查剩余空间后重试"
            done(result.isSuccess)
        }
    }

    fun create(note: Note, source: NoteSource, lines: Map<Long,Line>, done: (Boolean) -> Unit) = mutate(done) {
        dao.create(note.copy(count=lines.size))
        dao.extra(NoteExtra(note.uid,note.modified))
        dao.attach(source)
        dao.put(lines.map { (id,line) -> NoteInk(note.uid,line.encode(id)) })
    }

    fun edit(base: Note, note: Note, done: (Boolean) -> Unit = {}) = mutate(done) {
        merge(dao.find(note.uid),base,note)
    }

    private fun merge(current: Note, base: Note, incoming: Note, ack: String = current.lastDesktop) {
        val (primary,other) = mergeNotes(current,base,incoming)
        dao.update(primary.changed().copy(lastDesktop=ack))
        if (other != null) duplicate(current.uid,other,current.uid)
    }

    private fun duplicate(uid:String,other:Note,parent:String="") {
        val src=dao.source(uid)
        dao.create(other)
        dao.extra(NoteExtra(other.uid,other.modified,parent))
        dao.attach(NoteSource(other.uid,src.prompt,src.feedback,src.imageId,src.image))
        dao.put(dao.ink(uid).map { NoteInk(other.uid,it.line) })
    }

    // Only editable fields cross from desktop. Attachments and ink remain tablet-owned.
    private fun accept(push: JSONObject) {
        val uid = push.getString("uid")
        require(uid == "note-" + UUID.fromString(uid.removePrefix("note-")))
        val token = UUID.fromString(push.getString("token")).toString()
        val current = dao.lookup(uid)
        if (current?.lastDesktop == token) return
        val incoming = push.getJSONObject("fields").asNote(uid)
        val base = push.optJSONObject("base")?.asNote(uid)
        if (current == null) {
            check(base == null) { "平板缺少原笔记，请连接原设备" }
            dao.extra(NoteExtra(uid,incoming.modified))
            dao.create(incoming.copy(lastDesktop=token).changed())
            dao.attach(NoteSource(uid,"","",null,null))
        } else {
            merge(current,base ?: Note(uid=uid,title="",project=""),incoming,token)
        }
    }

    // Ink and its sync version commit together on the same writer as the free paper.
    fun save(uid: String, edit: Edit<Line>) {
        db.runInTransaction {
            edit.removed.keys.chunked(500).forEach { dao.remove(uid,it) }
            dao.put(edit.added.map { (id,line) -> NoteInk(uid,line.encode(id)) })
            val note = dao.find(uid)
            dao.update(note.copy(count=dao.count(uid)).changed())
        }
        refresh()
    }

    fun resolve(original:Note,copy:Note,merged:Note?,done:(Boolean)->Unit) = mutate(done) {
        check(dao.find(original.uid).version==original.version && dao.find(copy.uid).version==copy.version)
        val info=requireNotNull(dao.extra(copy.uid))
        check(info.parent==original.uid)
        dao.extra(info.copy(parent=""))
        if(merged!=null) {
            require(merged.uid==original.uid && merged.title.isNotBlank() && merged.body.length<=BODY_LIMIT)
            if(merged!=original) duplicate(original.uid,original.copy(uid="note-"+UUID.randomUUID(),
                title="合并前 · "+original.title.take(94),trash=true,lastDesktop="").changed())
            dao.update(merged.changed())
            dao.update(copy.copy(trash=true).changed())
        }
    }

    fun lines(uid: String) = dao.ink(uid).associate { it.line.id to it.line.restore() }
    fun source(uid: String) = dao.source(uid)
    fun searchText(trash:Boolean)=dao.searchText(trash)

    // Only the notes endpoint reads this database. Never accept a question key or file path.
    fun exchange(request: JSONObject,allowed:()->Boolean): JSONObject {
        val pick = request.optString("pick")
        val writable = request.optInt("schema")==2
        val push = if (writable) request.optJSONObject("push") else null
        val pair = queue.submit<Pair<JSONObject,PageSnapshot?>> {
            check(allowed()) { "笔记同步已关闭" }
            val ack=request.optJSONObject("confirm")
            if(ack!=null) {
                val uid=ack.getString("uid")
                val info=dao.extra(uid)
                if(info!=null && dao.lookup(uid)?.version==ack.getString("version") && info.confirmed!=ack.getString("version")) {
                    dao.extra(info.copy(confirmed=ack.getString("version")))
                    refresh()
                    main.post { lastSync=System.currentTimeMillis() }
                }
            }
            if (push != null) {
                require(pick == push.getString("uid"))
                db.runInTransaction {
                    check(allowed()) { "笔记同步已关闭" }
                    accept(push)
                }
                refresh()
            }
            val index = JSONArray()
            val notes = dao.list()
            for (n in notes) index.put(JSONObject().put("uid",n.uid).put("version",n.version))
            val out = JSONObject().put("index",index)
            val seen=dao.extras().associate { it.uid to it.confirmed }
            notes.firstOrNull { seen[it.uid]!=it.version }?.let { out.put("unconfirmed",it.uid) }
            if (writable) out.put("schema",2).put("ack",push?.getString("token"))
            val note = notes.find { it.uid == pick } ?: return@submit out to null
            val meta = JSONObject().put("uid",note.uid).put("version",note.version)
                .put("modified",note.modified).put("trash",note.trash)
            out.put("note",meta)
            if (note.trash && !writable) return@submit out to null
            if (writable) meta.put("body",note.body)
            val src = source(pick)
            meta.put("title",note.title).put("project",note.project).put("tags",note.tags)
                .put("favorite",note.favorite).put("prompt",src.prompt).put("feedback",src.feedback)
            val strokes = lines(pick)
            meta.put("count",strokes.size)
            out to PageSnapshot(pick,note.version,strokes.size,strokes,src.figure(),RoleCounts())
        }.get(8,TimeUnit.SECONDS)
        pair.second?.let { frame ->
            pair.first.getJSONObject("note").put("png",frame.encode(false,notebook=true).optString("png"))
        }
        return pair.first
    }
}

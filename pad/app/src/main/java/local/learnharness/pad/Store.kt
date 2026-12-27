package local.learnharness.pad

import android.content.Context
import androidx.ink.brush.Brush
import androidx.ink.brush.StockBrushes
import androidx.ink.storage.decode
import androidx.ink.storage.encode
import androidx.ink.strokes.Stroke
import androidx.ink.strokes.StrokeInputBatch
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

enum class Pen(val label: String, val width: Float) {
    MONO("等宽笔", 1.6f), INK("压感笔", 2.4f), MARK("荧光笔", 14f), ERASER("橡皮", 18f);

    fun brush(color: Int, size: Float): Brush {
        val family = when (this) {
            MONO -> StockBrushes.marker()
            INK -> StockBrushes.pressurePen()
            MARK -> StockBrushes.highlighter()
            ERASER -> error("Eraser has no brush")
        }
        return Brush.createWithColorIntArgb(family, color, size, 0.05f)
    }
}

enum class Paper(val label: String) { PLAIN("白纸"), GRID("方格"), RULED("横线"), DOTS("点阵") }

data class Line(val pen: Pen, val stroke: Stroke, val role: StepRole = StepRole.DRAFT) {
    val bounds = stroke.shape.computeBoundingBox()
    // The actual stroke stays unchanged, including the user's selected ink and pressure.
    val displayStroke = if (role != StepRole.DISCARDED) stroke else {
        val color = stroke.brush.colorIntArgb
        val faded = (color and 0x00ffffff) or ((color.ushr(24) * 2 / 5) shl 24)
        Stroke(pen.brush(faded,stroke.brush.size),stroke.inputs)
    }

    fun encode(id: Long): SavedLine {
        val bytes = ByteArrayOutputStream()
        stroke.inputs.encode(bytes)
        return SavedLine(id, pen.name, stroke.brush.colorIntArgb, stroke.brush.size, bytes.toByteArray(),role.name)
    }
}

@Entity
class SavedLine(@PrimaryKey val id: Long, val pen: String, val color: Int, val size: Float, val points: ByteArray,
                @ColumnInfo(defaultValue = "'DRAFT'") val role: String) {
    fun restore(): Line {
        val tool = Pen.valueOf(pen)
        return Line(tool, Stroke(tool.brush(color, size), StrokeInputBatch.decode(points.inputStream())),StepRole.valueOf(role))
    }
}

@Dao
interface Lines {
    @Query("SELECT * FROM SavedLine ORDER BY id") fun load(): List<SavedLine>
    @Insert(onConflict = OnConflictStrategy.REPLACE) fun put(rows: List<SavedLine>)
    @Query("DELETE FROM SavedLine WHERE id IN (:ids)") fun remove(ids: List<Long>)
}

private val addRole = object : Migration(1,2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE SavedLine ADD COLUMN role TEXT NOT NULL DEFAULT 'DRAFT'")
    }
}

@Database(entities = [SavedLine::class], version = 2, exportSchema = false)
abstract class PadDatabase : RoomDatabase() {
    abstract fun lines(): Lines
}

// One ordered writer across activity recreations. Never block pen input on compression or disk.
class Store(context: Context) {
    private val app = context.applicationContext
    private var opened: String? = null
    private var current: PadDatabase? = null

    // Only called by the serial writer. Never derive filenames from the prompt.
    private fun database(page: String): PadDatabase {
        if (page != opened) {
            require(page.isEmpty() || page.matches(Regex("[0-9a-f]{64}")))
            val name = if (page.isEmpty()) "paper.db" else "question-$page.db"
            current?.close()
            opened = null
            current = Room.databaseBuilder(app,PadDatabase::class.java,name).addMigrations(addRole).build()
            opened = page
        }
        return checkNotNull(current)
    }
    private val queue = Executors.newSingleThreadExecutor()
    internal val notebook = Notebook(app,queue)
    private val journal=InkJournal(app.filesDir)
    private fun drain(page:String) = journal.drain(page) { change ->
        if (page.startsWith("note-")) notebook.save(page,change)
        else {
            val db=database(page)
            val rows=change.added.map { (id,line) -> line.encode(id) }
            db.runInTransaction {
                change.removed.keys.chunked(500).forEach(db.lines()::remove)
                if(rows.isNotEmpty()) db.lines().put(rows)
            }
        }
    }

    internal class Sheet(val lines: Map<Long,Line>, val source: NoteSource? = null, val figure: QuestionFigure? = null)
    internal fun readExisting(key:String,done:(Map<Long,Line>?)->Unit)=queue.execute {
        done(runCatching {
            require(key.matches(Regex("[0-9a-f]{64}")))
            if(!app.getDatabasePath("question-$key.db").isFile)emptyMap()
            else database(key).lines().load().associate {it.id to it.restore()}
        }.getOrNull())
    }
    internal fun load(page: String, done: (Result<Sheet>) -> Unit) = queue.execute {
        done(runCatching {
            drain(page)
            if (page.startsWith("note-")) {
                val src = notebook.source(page)
                Sheet(notebook.lines(page),src,src.figure())
            } else Sheet(database(page).lines().load().associate { it.id to it.restore() })
        })
    }

    fun save(page: String, change: Edit<Line>, done: (Boolean) -> Unit) = queue.execute {
        journal.enqueue(page,change)
        done(runCatching { drain(page) }.isSuccess)
    }
    fun retry(page:String,done:(Boolean)->Unit) = queue.execute {
        done(runCatching { drain(page) }.isSuccess)
    }

    companion object {
        private var shared: Store? = null
        fun get(context: Context) = shared ?: Store(context).also { shared = it }
    }
}

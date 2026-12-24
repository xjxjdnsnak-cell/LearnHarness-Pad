package local.learnharness.pad

import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.runtime.*
import kotlin.math.*

data class Options(
    val undo: Boolean = true, val redo: Boolean = true, val scribble: Boolean = false,
    val quick: Boolean = false, val doubleKey: Boolean = false,
    val key: PenButton = PenButton.ERASE, val bottom: Boolean = false,
    val partial: Boolean = false, val filter: Filter = Filter.ALL, val once: Boolean = false,
    val diameter: Float = 18f, val rectangle: Boolean = false, val fit: Boolean = false,
    val steady: Boolean = true, val predict: Boolean = true
) {
    fun save(p: SharedPreferences) = p.edit().putBoolean("undo", undo).putBoolean("redo", redo)
        .putBoolean("scribble", scribble).putBoolean("quick", quick).putBoolean("doubleKey", doubleKey)
        .putString("key", key.name).putBoolean("bottom", bottom)
        .putBoolean("partial", partial).putString("filter", filter.name).putBoolean("once", once)
        .putFloat("diameter", diameter).putBoolean("rectangle", rectangle).putBoolean("fit", fit)
        .putBoolean("steady",steady).putBoolean("predict",predict).apply()
    companion object {
        fun read(p: SharedPreferences) = Options(p.getBoolean("undo", true), p.getBoolean("redo", true),
            p.getBoolean("scribble", false), p.getBoolean("quick", false), p.getBoolean("doubleKey", false),
            PenButton.valueOf(p.getString("key", "ERASE")!!),
            p.getBoolean("bottom", false), p.getBoolean("partial", false),
            Filter.valueOf(p.getString("filter", "ALL")!!), p.getBoolean("once", false),
            p.getFloat("diameter", 18f), p.getBoolean("rectangle", false), p.getBoolean("fit", false),
            p.getBoolean("steady",true), p.getBoolean("predict",true))
    }
}

// Keep the old objects untouched until pen-up. Canceling the gesture drops all preview changes.
class Erasure(private val original: Map<Long, Line>, private val options: Options, val radius: Float) {
    val fragments = mutableMapOf<Long, List<Line>>()
    private var last: Dot? = null
    val tip get() = last

    fun append(point: Dot) {
        val start = last ?: point
        val n = ceil(start.distance(point) / (radius * .65f)).toInt().coerceIn(1, 512)
        last = point
        for ((id, line) in original) {
            if (options.filter == Filter.MARKS && line.pen != Pen.MARK ||
                options.filter == Filter.WRITING && line.pen == Pen.MARK) continue
            val b = line.bounds ?: continue
            if (b.xMax < min(start.x, point.x)-radius || b.yMax < min(start.y, point.y)-radius ||
                b.xMin > max(start.x, point.x)+radius || b.yMin > max(start.y, point.y)+radius) continue
            val before = fragments[id] ?: listOf(line)
            if (before.isEmpty()) continue
            var changed = false
            var pieces = before.map { it.dots() }
            val reach = radius + line.stroke.brush.size * .5f
            for (i in 1..n) {
                val p = start.mix(point, i.toFloat()/n)
                pieces = pieces.flatMap { dots ->
                    val parts = cut(dots, p, reach)
                    if (parts == null) listOf(dots) else {
                        changed = true
                        if (options.partial) parts else emptyList()
                    }
                }
                if (pieces.isEmpty()) break
            }
            if (changed) fragments[id] = pieces.map { line.rebuild(it) }
        }
    }

    fun edit(newId: () -> Long): Edit<Line>? {
        if (fragments.isEmpty()) return null
        val added = mutableMapOf<Long, Line>()
        for ((id, lines) in fragments) lines.forEachIndexed { n, line ->
            added[if (n == 0) id else newId()] = line
        }
        return Edit(added, original.filterKeys { it in fragments })
    }
}

class Selection {
    var items by mutableStateOf<Map<Long, Line>>(emptyMap())
        private set
    var clipboard by mutableStateOf<List<Line>>(emptyList())
        private set
    var moving = false
        private set
    var x = 0f
        private set
    var y = 0f
        private set
    private var rectangle = false
    private val outline = mutableListOf<Dot>()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private fun bounds(lines: Collection<Line>): Area? {
        val boxes = lines.mapNotNull { it.bounds }
        if (boxes.isEmpty()) return null
        return Area(boxes.minOf { it.xMin }, boxes.minOf { it.yMin }, boxes.maxOf { it.xMax }, boxes.maxOf { it.yMax })
    }
    fun clear() { items = emptyMap(); cancel() }
    fun cancel() { moving = false; x = 0f; y = 0f; outline.clear() }
    fun start(point: Dot, rect: Boolean, pad: Float) {
        cancel()
        moving = bounds(items.values)?.includes(point, pad) == true
        if (!moving) items = emptyMap()
        rectangle = rect
        outline.add(point)
    }
    fun append(p: Dot) {
        val first = outline.firstOrNull() ?: return
        if (moving) { x = p.x-first.x; y = p.y-first.y }
        else if (rectangle && outline.size > 1) outline[1] = p
        else outline.add(p)
    }

    fun finish(lines: Map<Long, Line>, fullyInside: Boolean): Edit<Line>? {
        if (moving) {
            val edit = if (hypot(x,y) > .3f) transform(dx = x, dy = y) else null
            cancel()
            return edit
        }
        if (outline.size >= 2) {
            val area = Area.of(outline)
            items = lines.filterValues { line ->
                val b = line.bounds ?: return@filterValues false
                if (!area.overlaps(Area(b.xMin,b.yMin,b.xMax,b.yMax))) return@filterValues false
                val dots = line.dots()
                fun inside(p: Dot) = area.includes(p) && (rectangle || enclosed(p, outline))
                if (fullyInside) dots.all(::inside)
                else dots.any(::inside) || (1 until dots.size).any { i ->
                    val a = dots[i-1]
                    val q = dots[i]
                    val n = ceil(a.distance(q)/3f).toInt().coerceAtMost(512)
                    (1 until n).any { inside(a.mix(q,it.toFloat()/n)) }
                }
            }
        }
        cancel()
        return null
    }

    fun copy() { clipboard = items.values.toList() }
    fun classify(role: StepRole): Edit<Line>? {
        val edit = markSteps(items,role,Line::role) { line, next -> line.copy(role=next) } ?: return null
        items = items + edit.added
        return edit
    }
    fun paste(at: Dot, newId: () -> Long): Edit<Line>? {
        val box = bounds(clipboard) ?: return null
        items = clipboard.associate { line -> newId() to line.rebuild(line.dots().map {
            it.copy(x = it.x-box.cx+at.x, y = it.y-box.cy+at.y)
        }) }
        return Edit(added = items)
    }
    fun delete(): Edit<Line>? {
        if (items.isEmpty()) return null
        return Edit(removed = items).also { clear() }
    }

    fun transform(dx: Float = 0f, dy: Float = 0f, scale: Float = 1f, angle: Float = 0f,
                  rgb: Int? = null, width: Float = 1f): Edit<Line>? {
        val box = bounds(items.values) ?: return null
        val old = items
        val c = cos(angle)*scale
        val s = sin(angle)*scale
        items = old.mapValues { (_, line) ->
            val brush = line.stroke.brush
            val color = rgb?.let { (brush.colorIntArgb and -0x1000000) or (it and 0xffffff) } ?: brush.colorIntArgb
            line.rebuild(line.dots().map {
                val u = it.x-box.cx
                val v = it.y-box.cy
                it.copy(x = box.cx+dx+c*u-s*v, y = box.cy+dy+s*u+c*v)
            }, color, brush.size*width*scale)
        }
        return Edit(items, old)
    }

    fun draw(canvas: Canvas, scale: Float) {
        val path = Path()
        val pad = 6f/scale
        val box = bounds(items.values)
        if (box != null) path.addRect(box.left+x-pad,box.top+y-pad,box.right+x+pad,box.bottom+y+pad,Path.Direction.CW)
        else if (outline.size >= 2) {
            val a = Area.of(outline)
            if (rectangle) path.addRect(a.left,a.top,a.right,a.bottom,Path.Direction.CW)
            else {
                path.moveTo(outline.first().x,outline.first().y)
                outline.forEach { path.lineTo(it.x,it.y) }
                path.close()
            }
        } else return
        paint.style = Paint.Style.FILL
        paint.color = 0x16294e88
        paint.pathEffect = null
        canvas.drawPath(path, paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.4f/scale
        paint.color = 0xff294e88.toInt()
        paint.pathEffect = DashPathEffect(floatArrayOf(pad, pad*.6f), 0f)
        canvas.drawPath(path, paint)
    }
}

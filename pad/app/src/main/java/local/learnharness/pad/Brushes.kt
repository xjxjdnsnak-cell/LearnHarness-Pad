package local.learnharness.pad

import android.content.SharedPreferences
import android.view.MotionEvent
import androidx.compose.runtime.*
import androidx.ink.strokes.*
import org.json.JSONArray
import kotlin.math.*

data class Favorite(
    val type: Pen, val rgb: Int, val width: Float = type.width,
    val opacity: Float = if (type == Pen.MARK) .4f else 1f,
    val smooth: Float = 0f, val strength: Float = .85f, val curve: Float = 1f,
    val edge: Float = .15f, val speed: Float = .1f
) {
    val argb get() = ((opacity*255).roundToInt() shl 24) or (rgb and 0xffffff)
    // Immutable presets can share their native Ink brush across strokes.
    internal val inkBrush by lazy { type.brush(argb, width) }
    fun json() = JSONArray(listOf(type.name, rgb, width, opacity, smooth, strength, curve, edge, speed))

    companion object {
        val initial = listOf(
            Favorite(Pen.MONO, 0xff17212b.toInt()),
            Favorite(Pen.INK, 0xff245db8.toInt()),
            Favorite(Pen.MONO, 0xffd04440.toInt(), 1.8f),
            Favorite(Pen.MONO, 0xff7e4f9f.toInt(), 1.4f),
            Favorite(Pen.MARK, 0xffffcf32.toInt()))
        fun read(a: JSONArray): Favorite {
            fun f(i: Int) = a.getDouble(i).toFloat()
            return Favorite(Pen.valueOf(a.getString(0)), a.getInt(1), f(2), f(3), f(4), f(5), f(6), f(7), f(8))
        }
    }
}

enum class Mode { WRITE, ERASE, LASSO }
enum class Filter(val label: String) { ALL("全部"), WRITING("普通笔"), MARKS("荧光笔") }
enum class PenButton(val label: String) { ERASE("临时擦除"), SELECT("临时套索"), OFF("无操作") }

class PenCase(private val prefs: SharedPreferences) {
    private val stored = runCatching {
        val a = JSONArray(prefs.getString("pens", "[]"))
        List(a.length()) { Favorite.read(a.getJSONArray(it)) }
    }.getOrNull()
    var pens by mutableStateOf(stored?.takeIf { it.isNotEmpty() } ?: Favorite.initial)
        private set
    var index by mutableIntStateOf(prefs.getInt("active", 0).coerceIn(pens.indices))
        private set
    var mode by mutableStateOf(Mode.WRITE)
    var previous = if (index == 0) 1 else 0
    val current get() = pens[index]

    fun select(at: Int) {
        if (at != index) previous = index
        index = at
        mode = Mode.WRITE
        prefs.edit().putInt("active", at).apply()
    }

    private fun replace(next: List<Favorite>, active: Int) {
        if (next.isEmpty()) return
        index = active.coerceIn(next.indices)
        previous = (if (index > 0) index-1 else 1).coerceIn(next.indices)
        pens = next
        mode = Mode.WRITE
        prefs.edit().putString("pens", JSONArray(next.map { it.json() }).toString())
            .putInt("active", index).apply()
    }
    fun update(p: Favorite) = replace(pens.toMutableList().apply { set(index, p) }, index)
    fun add(p: Favorite) = replace(pens + p, pens.size)
    fun delete() = replace(pens.filterIndexed { i, _ -> i != index }, index)
    fun move(from: Int, to: Int) {
        if (from !in pens.indices || to !in pens.indices || from == to) return
        val order = pens.indices.toMutableList()
        order.add(to, order.removeAt(from))
        replace(order.map { pens[it] }, order.indexOf(index))
    }
}

// Feed transformed input, including coalesced points, to Ink's low-latency renderer.
// Predictions get a separate filter state so they can never affect the permanent path.
internal fun usePrediction(dx: Float, dy: Float, aheadX: Float, aheadY: Float, density: Float): Boolean {
    // Cap errant forecasts at slow speeds and reject estimates pointing behind a corner.
    val limit = minOf(10f * density, 3f * hypot(dx,dy) + .5f * density)
    return dx * aheadX + dy * aheadY > 0f && aheadX * aheadX + aheadY * aheadY <= limit * limit
}

internal fun steadyWeight(distanceDp: Float, elapsedMs: Long, turn: Boolean, ending: Boolean): Float {
    if (turn || ending || elapsedMs !in 1L..24L || distanceDp <= 0f) return 0f
    // Limit lag in both time and screen distance, regardless of zoom and sample rate.
    val slow = (1f - distanceDp / (elapsedMs * .45f)).coerceIn(0f,1f)
    return minOf(3f / (3f + elapsedMs) * slow, .38f, .32f / distanceDp)
}

class InputFilter(private val pen: Favorite, private val density: Float, private val steady: Boolean = false) {
    private var lastDx = 0f
    private var lastDy = 0f
    private var lastX=0f
    private var lastY=0f
    private var lastTime=-1L
    private var start = 0L
    private val props = arrayOf(MotionEvent.PointerProperties())
    private val coords = arrayOf(MotionEvent.PointerCoords())

    // null means Ink can consume the original event. Only callers of obtain own a copy.
    fun map(e: MotionEvent, i: Int, prediction: Boolean = false): MotionEvent? {
        if (steady && prediction) return null
        if(lastTime<0) start=e.eventTime
        var x=lastX
        var y=lastY
        var ms=lastTime
        var dx=lastDx
        var dy=lastDy
        var out: MotionEvent? = null
        for (n in 0..e.historySize) {
            val c = coords[0]
            val historical = n < e.historySize
            val time = if (historical) e.getHistoricalEventTime(n) else e.eventTime
            if (historical) e.getHistoricalPointerCoords(i, n, c) else e.getPointerCoords(i, c)
            if(ms<0){x=c.x;y=c.y;ms=time}
            val ending = !historical && (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_POINTER_UP)
            val stepX = c.x-x
            val stepY = c.y-y
            val weight = when {
                steady && !prediction -> steadyWeight(hypot(stepX,stepY)/density, time-ms,
                    dx*stepX + dy*stepY <= 0f, ending)
                ending -> 0f
                pen.smooth > 0 -> pen.smooth * .72f
                else -> 0f
            }
            dx = stepX
            dy = stepY
            c.x += (x-c.x)*weight
            c.y += (y-c.y)*weight
            if (pen.type == Pen.INK) {
                val velocity = hypot(c.x-x, c.y-y) / (density * (time-ms).coerceAtLeast(1))
                val taper = if (ending) pen.edge else pen.edge*(1f-(time-start)/50f).coerceIn(0f, 1f)
                c.pressure = tunedPressure(c.pressure, pen.strength, pen.curve, velocity, pen.speed, taper)
            }
            x=c.x; y=c.y; ms=time
            if (steady && weight == 0f && e.historySize == 0 && e.pointerCount == 1) break
            if (out == null) {
                e.getPointerProperties(i, props[0])
                val action = when (e.actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN -> MotionEvent.ACTION_DOWN
                    MotionEvent.ACTION_POINTER_UP -> MotionEvent.ACTION_UP
                    else -> e.actionMasked
                }
                out = MotionEvent.obtain(e.downTime, time, action, 1, props, coords, e.metaState,
                    e.buttonState, e.xPrecision, e.yPrecision, e.deviceId, e.edgeFlags, e.source, e.flags)
            } else out.addBatch(time, coords, e.metaState)
        }
        if (!prediction) {
            lastX=x; lastY=y; lastTime=ms
            lastDx=dx; lastDy=dy
        }
        return out
    }
}

fun Line.dots(): List<Dot> {
    val point = StrokeInput()
    return List(stroke.inputs.size) {
        stroke.inputs.populate(it, point)
        Dot(point.x, point.y, point.elapsedTimeMillis, point.pressure, point.tiltRadians, point.orientationRadians)
    }
}

fun Line.rebuild(points: List<Dot>, color: Int = stroke.brush.colorIntArgb, width: Float = stroke.brush.size): Line {
    val original = stroke.inputs
    val batch = MutableStrokeInputBatch()
    var last: Dot? = null
    for (p in points) {
        if (p.x == last?.x && p.y == last.y && p.ms == last.ms) continue
        batch.add(original.getToolType(), p.x, p.y, p.ms-points.first().ms, original.getStrokeUnitLengthCm(),
            if (original.hasPressure()) p.pressure.coerceIn(0f,1f) else StrokeInput.NO_PRESSURE,
            if (original.hasTilt()) p.tilt.coerceIn(0f,Math.PI.toFloat()/2) else StrokeInput.NO_TILT,
            if (original.hasOrientation()) p.orientation.coerceIn(0f,Math.PI.toFloat()*2) else StrokeInput.NO_ORIENTATION)
        last = p
    }
    return Line(pen, Stroke(pen.brush(color, width.coerceIn(.3f, 80f)), batch),role)
}

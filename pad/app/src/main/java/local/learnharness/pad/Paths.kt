package local.learnharness.pad

import kotlin.math.*

data class Dot(val x: Float, val y: Float, val ms: Long = 0, val pressure: Float = -1f,
               val tilt: Float = -1f, val orientation: Float = -1f) {
    fun distance(q: Dot) = hypot(x-q.x, y-q.y)
    fun mix(q: Dot, t: Float) = Dot(x+(q.x-x)*t, y+(q.y-y)*t, ms+((q.ms-ms)*t).roundToLong(),
        pressure+(q.pressure-pressure)*t, tilt+(q.tilt-tilt)*t, orientation+(q.orientation-orientation)*t)
}

data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val cx get() = (left+right)/2
    val cy get() = (top+bottom)/2
    fun includes(p: Dot, pad: Float = 0f) = p.x >= left-pad && p.x <= right+pad &&
        p.y >= top-pad && p.y <= bottom+pad
    fun overlaps(other: Area) = left <= other.right && right >= other.left &&
        top <= other.bottom && bottom >= other.top
    companion object {
        fun of(points: List<Dot>) = Area(points.minOf { it.x }, points.minOf { it.y },
            points.maxOf { it.x }, points.maxOf { it.y })
    }
}

// Clip the actual segments, including crossings with no input sample inside the disk.
// Null means no change. An empty list means the whole stroke was erased.
fun cut(points: List<Dot>, center: Dot, radius: Float): List<List<Dot>>? {
    if (points.size == 1) return if (points.first().distance(center) < radius) emptyList() else null
    val pieces = mutableListOf<List<Dot>>()
    var part = mutableListOf(points.first())
    var hit = false
    for (i in 1 until points.size) {
        val a = points[i-1]
        val b = points[i]
        val dx = b.x-a.x
        val dy = b.y-a.y
        val d = dx*dx + dy*dy
        val x = a.x-center.x
        val y = a.y-center.y
        if (d < 1e-10f) {
            if (a.distance(center) < radius) { hit = true; part.clear() } else part.add(b)
            continue
        }
        val mid = -(x*dx+y*dy)/d
        val cross = x*dy-y*dx
        val gap = radius*radius - cross*cross/d
        if (gap <= 0f) { part.add(b); continue }
        val half = sqrt(gap/d)
        val start = mid-half
        val end = mid+half
        if (start >= 1f || end <= 0f) { part.add(b); continue }
        hit = true
        if (start > 0f) part.add(a.mix(b, start))
        if (part.size >= 2) pieces.add(part)
        part = mutableListOf()
        if (end < 1f) {
            part.add(a.mix(b, end))
            part.add(b)
        }
    }
    if (!hit) return null
    if (part.size >= 2) pieces.add(part)
    return pieces
}

fun enclosed(p: Dot, polygon: List<Dot>): Boolean {
    var inside = false
    var a = polygon.last()
    for (b in polygon) {
        if ((a.y > p.y) != (b.y > p.y) && p.x < (b.x-a.x)*(p.y-a.y)/(b.y-a.y)+a.x) inside = !inside
        a = b
    }
    return inside
}

fun isScribble(path: List<Dot>, minSpan: Float): Boolean {
    if (path.size < 8 || path.last().ms-path.first().ms > 1300) return false
    val box = Area.of(path)
    val w = box.right-box.left
    val h = box.bottom-box.top
    val span = max(w,h)
    if (span < minSpan || min(w,h) < minSpan * .25f) return false
    var direction = 0
    var turns = 0
    fun axis(p: Dot) = if (w >= h) p.x else p.y
    var extreme = axis(path.first())
    for (p in path) {
        val v = axis(p)
        if (abs(v-extreme) > span * .45f) {
            val next = if (v > extreme) 1 else -1
            if (next == -direction) turns++
            direction = next
            extreme = v
        } else if ((v-extreme)*direction > 0f) extreme = v
    }
    return turns >= 4
}

fun tunedPressure(raw: Float, response: Float, curve: Float, speed: Float, speedFactor: Float,
                  edge: Float): Float {
    val value = raw.coerceIn(0f, 1f).pow(curve) * response
    // The stock Ink pressure brush maps the final fifth of the input range to its width change.
    return .8f + .2f * (value - speed.coerceIn(0f, 1f)*speedFactor - edge).coerceIn(0f, 1f)
}

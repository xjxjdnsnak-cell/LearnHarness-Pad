package local.learnharness.pad

import kotlin.math.abs
import kotlin.math.max

internal const val MAX_REGIONS = 8

internal fun Area.padded(margin: Float) = Area(left-margin,top-margin,right+margin,bottom+margin)
internal fun Area.unionWith(other: Area) = Area(minOf(left,other.left),minOf(top,other.top),
    maxOf(right,other.right),maxOf(bottom,other.bottom))
internal val Area.span get() = max(right-left,bottom-top)

internal data class Region(val outline: List<Dot>) {
    val box = Area.of(outline)
    val detail = box.padded(max(5f,box.span*.13f))

    companion object {
        // A pen loop closes on lift. A deliberate diagonal drag makes a box.
        fun from(points: List<Dot>, zoom: Float): Region? {
            if (points.size < 2) return null
            val b = Area.of(points)
            if (b.span*zoom < 12 || minOf(b.right-b.left,b.bottom-b.top)*zoom < 5) return null
            val start = points.first()
            val end = points.last()
            val length = start.distance(end)
            val straight = length > b.span*.8f && points.all {
                abs((end.x-start.x)*(it.y-start.y)-(end.y-start.y)*(it.x-start.x)) <= length*b.span*.06f
            }
            return if (straight) Region(listOf(Dot(b.left,b.top),Dot(b.right,b.top),
                Dot(b.right,b.bottom),Dot(b.left,b.bottom))) else Region(points.toList())
        }
    }
}

// Keep the number clear of small symbols. The same calculation works in
// screen pixels for the reader and paper coordinates for handwritten work.
internal fun Area.badge(view:Area, gap:Float, used:List<Dot> = emptyList()):Dot {
    val corners=listOf(Dot(right+gap,top),Dot(left-gap,top),Dot(right+gap,bottom),Dot(left-gap,bottom),
        Dot(right,top-gap),Dot(left,bottom+gap))
    return corners.firstOrNull { p -> view.includes(p,-gap) && used.none { it.distance(p)<2*gap } }
        ?: corners.firstOrNull { view.includes(it,-gap) } ?: Dot(right,top)
}

// Prefer the upper left edge. For overlapping selections, move later labels
// along their own boundaries so that both numbers remain legible.
internal fun labelPositions(regions: List<Region>, zoom: Float): List<Dot> {
    val labels = mutableListOf<Dot>()
    for (region in regions) {
        val free = region.outline.asSequence().filter { p ->
            labels.none { it.distance(p)*zoom < 26f }
        }
        labels.add(free.minByOrNull { it.x+it.y } ?: region.outline.minBy { it.x+it.y })
    }
    return labels
}

// Bound context to the relevant neighborhood on an infinite page. Keep the
// entire diagram when any selection touches it, even without annotation ink.
internal fun overviewBox(regions: List<Region>, figure: Area?, ink: List<Area>): Area {
    val focus = regions.map { it.detail }.reduce(Area::unionWith)
    val context = focus.padded(max(72f,focus.span*.32f))
    val diagram = figure?.takeIf { area -> regions.any { it.detail.overlaps(area) } }
    val base = diagram?.let { focus.unionWith(it) } ?: focus
    val nearby = ink.filter { it.overlaps(context) && it.span <= max(700f,base.span*3) }
    return nearby.fold(base,Area::unionWith).let { it.padded(max(12f,it.span*.08f)) }
}

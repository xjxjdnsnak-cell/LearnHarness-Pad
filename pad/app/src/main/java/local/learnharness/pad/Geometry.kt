package local.learnharness.pad

import kotlin.math.*

enum class Figure(val label: String, val hint: String) {
    FREE("手写", "停笔半秒识别图形"),
    LINE("直线", "拖出线段"),
    DASH("虚线", "拖出虚线"),
    ARROW("箭头", "从尾部拖向箭头"),
    CIRCLE("圆", "从圆心拖出半径"),
    OVAL("椭圆", "沿外框对角线拖动"),
    RECT("矩形", "沿对角线拖动"),
    TRIANGLE("三角形", "沿外框对角线拖动"),
    AXES("坐标轴", "从原点拖向任一角"),
    RULER("直尺", "拖两端调角度，拖尺身移动，沿上边画线"),
    LENS("放大写", "上方用笔定位，下方放大书写")
}

typealias Trace = List<Dot>
typealias Drawing = List<Trace>

private const val TAU = 2 * PI
private fun segment(a: Dot, b: Dot) = listOf(a,b)

data class Edge(val a: Dot, val b: Dot) {
    val length = a.distance(b)
    val angle = atan2(b.y-a.y, b.x-a.x)
    private val ux = cos(angle)
    private val uy = sin(angle)
    fun at(t: Float, normal: Float = 0f) = Dot(a.x+ux*t-uy*normal, a.y+uy*t+ux*normal)
    fun along(p: Dot) = (p.x-a.x)*ux + (p.y-a.y)*uy
    fun side(p: Dot) = (p.y-a.y)*ux - (p.x-a.x)*uy
    fun project(p: Dot) = at(along(p).coerceIn(0f,length))
    fun snapStep(enabled: Boolean): Int? {
        if (!enabled || length == 0f) return null
        val n = (angle/STEP).roundToInt()
        return n.takeIf { abs(n*STEP-angle) < .055f }
    }
    fun snapped(enabled: Boolean): Dot {
        val target = (snapStep(enabled) ?: return b)*STEP
        return Dot(a.x+length*cos(target),a.y+length*sin(target))
    }

    private companion object { const val STEP = (PI/12).toFloat() }
}

private fun ellipse(cx: Float, cy: Float, rx: Float, ry: Float): Trace {
    val n = (TAU*max(rx,ry)/3).roundToInt().coerceIn(64,720)
    return List(n+1) { i ->
        val angle = TAU*i/n
        Dot(cx+rx*cos(angle).toFloat(),cy+ry*sin(angle).toFloat())
    }
}

private fun arrow(a: Dot, b: Dot): Drawing {
    val e = Edge(a,b)
    val head = min(11f, e.length*.24f)
    return listOf(segment(a,b), listOf(e.at(e.length-head,head*.46f),b,e.at(e.length-head,-head*.46f)))
}

fun construct(type: Figure, a: Dot, b: Dot, snap: Boolean = true, spacing: Float = 20f): Drawing {
    val edge = Edge(a,b)
    if (edge.length < 1f) return emptyList()
    val end = edge.snapped(snap)
    val x = abs(a.x-b.x)
    val y = abs(a.y-b.y)
    val cx = (a.x+b.x)/2
    val cy = (a.y+b.y)/2
    if (type in listOf(Figure.OVAL, Figure.RECT, Figure.TRIANGLE, Figure.AXES) && min(x,y) < 1f) return emptyList()
    return when (type) {
        Figure.LINE, Figure.RULER -> listOf(segment(a,end))
        Figure.ARROW -> arrow(a,end)
        Figure.DASH -> {
            val axis = Edge(a,end)
            val count = ceil(axis.length/14f).toInt().coerceIn(1,400)
            val unit = axis.length/(count-.35f)
            List(count) { i -> segment(axis.at(i*unit),axis.at((i+.65f)*unit)) }
        }
        Figure.CIRCLE -> listOf(ellipse(a.x,a.y,edge.length,edge.length))
        Figure.OVAL -> listOf(ellipse(cx,cy,x/2,y/2))
        Figure.RECT -> listOf(listOf(a,Dot(b.x,a.y),b,Dot(a.x,b.y),a))
        Figure.TRIANGLE -> {
            val top = Dot(cx,min(a.y,b.y))
            listOf(listOf(top,Dot(min(a.x,b.x),cy+y/2),Dot(max(a.x,b.x),cy+y/2),top))
        }
        Figure.AXES -> buildList {
            addAll(arrow(Dot(a.x-x,a.y),Dot(a.x+x,a.y)))
            addAll(arrow(Dot(a.x,a.y+y),Dot(a.x,a.y-y)))
            val unit = max(5f,spacing)
            for (sign in listOf(-1,1)) {
                for (i in 1..((x-7)/unit).toInt().coerceAtMost(200)) {
                    val px = a.x + sign*i*unit
                    add(segment(Dot(px,a.y),Dot(px,a.y-if(i%5==0) 7f else 4f)))
                }
                for (i in 1..((y-7)/unit).toInt().coerceAtMost(200)) {
                    val py = a.y + sign*i*unit
                    add(segment(Dot(a.x,py),Dot(a.x+if(i%5==0) 7f else 4f,py)))
                }
            }
        }
        else -> emptyList()
    }
}

data class Fit(val figure: Figure, val trace: Trace)

// Each half starts and ends at widely separated points, even on a closed loop.
// Cap the recursion: a noisy handwriting sample should just fail the shape test.
private fun simplify(path: Trace, tol: Float, depth: Int = 0): Trace {
    val axis = Edge(path.first(),path.last())
    if (path.size < 3 || depth >= 5) return listOf(axis.a,axis.b)
    val far = (1 until path.lastIndex).maxBy { path[it].distance(axis.project(path[it])) }
    if (path[far].distance(axis.project(path[far])) < tol) return listOf(axis.a,axis.b)
    return simplify(path.subList(0,far+1),tol,depth+1).dropLast(1) +
        simplify(path.subList(far,path.size),tol,depth+1)
}

fun recognize(points: Trace, zoom: Float, snap: Boolean): Fit? {
    if (points.size < 3) return null
    val axis = Edge(points.first(),points.last())
    val area = Area.of(points)
    val w = area.right-area.left
    val h = area.bottom-area.top
    val span = max(w,h)
    if (span*zoom < 28f) return null
    var length = 0f
    for (i in 1 until points.size) length += points[i-1].distance(points[i])
    if (axis.length >= .9f*span && length < axis.length*1.16f &&
        points.all { abs(axis.side(it)) < max(2.4f/zoom,axis.length*.045f) }) {
        return Fit(Figure.LINE,segment(axis.a,axis.snapped(snap)))
    }
    if (axis.length > .19f*span || min(w,h)*zoom < 17f || min(w,h) < .2f*span ||
        length > 2.45f*(w+h) || length < 1.24f*(w+h)) return null
    val ring = points.dropLast(1)+axis.a
    val opposite = ring.indices.maxBy { ring[it].distance(axis.a) }
    val tol = min(w,h)*.095f
    val vertices = (simplify(ring.subList(0,opposite+1),tol).dropLast(1) +
        simplify(ring.subList(opposite,ring.size),tol).dropLast(1)).toMutableList()
    // The first sample may be halfway along an edge.
    if (vertices.size > 3 && axis.a.distance(Edge(vertices.last(),vertices[1]).project(axis.a)) < tol)
        vertices.removeAt(0)
    if (vertices.size == 3 && abs(Edge(vertices[0],vertices[1]).side(vertices[2])) > .22f*span)
        return Fit(Figure.TRIANGLE,vertices+vertices.first())
    if (vertices.size == 4) {
        val corners = listOf(Dot(area.left,area.top),Dot(area.right,area.top),
            Dot(area.right,area.bottom),Dot(area.left,area.bottom))
        if (corners.all { c -> vertices.any { it.distance(c) < min(w,h)*.19f } } &&
            points.all { min(w/2-abs(it.x-area.cx),h/2-abs(it.y-area.cy)) < tol*1.5f })
            return Fit(Figure.RECT,corners+corners.first())
    }
    val error = points.map { abs(hypot((it.x-area.cx)*2/w,(it.y-area.cy)*2/h)-1f) }
    if (error.average() > .095 || error.max() > .26f) return null
    val radius = (w+h)/4
    return if (abs(w-h) < .12f*span) Fit(Figure.CIRCLE,ellipse(area.cx,area.cy,radius,radius))
        else Fit(Figure.OVAL,ellipse(area.cx,area.cy,w/2,h/2))
}

// A single transform controls both the zoom window and its input hit testing.
// All sizes here are display dp. Stored points are always in paper coordinates.
data class Lens(val camera: Camera, val width: Float, val height: Float, val factor: Float, val focus: Dot) {
    val divider = height*.59f
    val scale = camera.scale*factor
    val cx = width/2
    val cy = (height+divider)/2
    val halfW = width/2/factor
    val halfH = (height-divider)/2/factor
    val x = (focus.x*camera.scale+camera.dx).coerceIn(halfW,width-halfW)
    val y = (focus.y*camera.scale+camera.dy).coerceIn(halfH,divider-halfH)
    val magnified = Camera(scale,cx-(x-camera.dx)*factor,cy-(y-camera.dy)*factor)
    fun anchor() = Dot((x-camera.dx)/camera.scale,(y-camera.dy)/camera.scale)
}

fun Camera.toPaper(x: Float,y: Float) = Dot((x-dx)/scale,(y-dy)/scale)

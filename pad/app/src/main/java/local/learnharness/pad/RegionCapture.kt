package local.learnharness.pad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import androidx.compose.runtime.*
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import kotlin.math.ceil
import kotlin.math.min

private fun Line.area() = bounds?.let { Area(it.xMin,it.yMin,it.xMax,it.yMax) }

// All points live in paper coordinates. No circles are placed in the stroke
// store, undo stack, live preview, or submitted worksheet.
internal class RegionCapture(
    private val figure: QuestionFigure?,
    lines: Collection<Line>,
    val quotes: ReaderQuotes,
    private val redraw: () -> Unit
) {
    private val diagram = figure?.rect?.let { Area(it.left,it.top,it.right,it.bottom) }
    private val ink = lines.mapNotNull { line -> line.area()?.let { it to line } }
    private val regions get() = quotes.items.mapNotNull { it.region }
    private val trail = mutableListOf<Dot>()
    private val mask = Paint(Paint.ANTI_ALIAS_FLAG)
    var pointer by mutableIntStateOf(-1)
        private set
    fun start(id: Int, p: Dot) {
        quotes.message = ""
        pointer = id
        trail.add(p)
        redraw()
    }

    fun move(p: Dot, zoom: Float) {
        if (trail.last().distance(p)*zoom < 1.5f) return
        trail.add(p)
        redraw()
    }

    fun finish(zoom: Float) {
        val region = Region.from(trail,zoom)
        when {
            region == null -> quotes.message = "请圈大一点，或沿对角线拖出方框"
            diagram?.overlaps(region.box) != true && ink.none { it.first.overlaps(region.box) } ->
                quotes.message = "没有圈到笔迹或题图，请重新圈选"
            else -> quotes.addRegion(region)
        }
        cancel()
    }

    fun cancel() {
        pointer = -1
        trail.clear()
        redraw()
    }

    fun remove(i: Int) {
        quotes.remove(i)
        redraw()
    }

    fun draw(canvas: Canvas, zoom: Float) {
        drawRegions(canvas,regions,quotes.inkNumbers,zoom,mask,trail)
    }

    fun snapshot(): CaptureSource? {
        val selected=regions
        if (selected.isEmpty()) return null
        return CaptureSource(figure,ink,selected,quotes.inkNumbers,overviewBox(selected,diagram,ink.map { it.first }))
    }
}

private val accent = 0xff294e88.toInt()

private fun drawRegions(canvas: Canvas, regions: List<Region>, numbers: List<Int>, zoom: Float, paint: Paint,
                        trail: List<Dot>? = null) {
    regions.forEach { drawOutline(canvas,it.outline,true,zoom,paint) }
    if (trail!=null && trail.size>1) drawOutline(canvas,trail,false,zoom,paint)
    if (regions.isEmpty()) return
    // The exported overview retains its original numbering and scale.
    val labels=if(trail==null)labelPositions(regions,zoom) else {
        val viewport=canvas.clipBounds.let { Area(it.left.toFloat(),it.top.toFloat(),it.right.toFloat(),it.bottom.toFloat()) }
        buildList { for(region in regions) add(region.box.badge(viewport,16f/zoom,this)) }
    }
    labels.forEachIndexed { i,p -> drawLabel(canvas,p,numbers[i],zoom,paint) }
}

private fun drawOutline(canvas: Canvas, points: List<Dot>, closed: Boolean, zoom: Float, paint: Paint) {
    val path = Path()
    path.moveTo(points.first().x,points.first().y)
    for (i in 1 until points.size) path.lineTo(points[i].x,points[i].y)
    if (closed) path.close()
    paint.strokeJoin = Paint.Join.ROUND
    paint.strokeCap = Paint.Cap.ROUND
    paint.style = Paint.Style.STROKE
    paint.color = 0xcfffffff.toInt()
    paint.strokeWidth = 4.5f/zoom
    canvas.drawPath(path,paint)
    paint.color = accent
    paint.strokeWidth = 2.3f/zoom
    canvas.drawPath(path,paint)
}

private fun drawLabel(canvas: Canvas, p: Dot, number: Int, zoom: Float, paint: Paint) {
    paint.style = Paint.Style.FILL
    paint.color = Color.WHITE
    canvas.drawCircle(p.x,p.y,12.5f/zoom,paint)
    paint.color = accent
    canvas.drawCircle(p.x,p.y,11f/zoom,paint)
    paint.color = Color.WHITE
    paint.textAlign = Paint.Align.CENTER
    paint.textSize = 14f/zoom
    paint.isFakeBoldText = true
    canvas.drawText(number.toString(),p.x,p.y-(paint.ascent()+paint.descent())/2,paint)
}

internal data class RegionImage(val bitmap: Bitmap,val discarded: Int)

// Re-render the original diagram and vectors, independent of screen resolution,
// scroll position, paper texture, transient tools and visible UI.
internal class CaptureSource(
    private val figure: QuestionFigure?,
    private val ink: List<Pair<Area,Line>>,
    val regions: List<Region>,
    val numbers: List<Int>,
    private val overview: Area
) {
    fun render(index: Int, detailLimit: Float=1600f): RegionImage {
        val context = index==0
        val box = if (context) overview else regions[index-1].detail
        val scale = if (context) min(6f,1920f/box.span) else min(16f,detailLimit/box.span)
        val border = if (context) 32 else 8
        val w = ceil((box.right-box.left)*scale).toInt()+2*border
        val h = ceil((box.bottom-box.top)*scale).toInt()+2*border
        val bitmap = Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val matrix = Matrix().apply {
            setScale(scale,scale)
            postTranslate(border-box.left*scale,border-box.top*scale)
        }
        canvas.concat(matrix)
        figure?.draw(canvas)
        val renderer = CanvasStrokeRenderer.create()
        var discarded = 0
        val visible = box.padded(border/scale)
        for ((bounds,line) in ink) {
            if (!bounds.overlaps(visible)) continue
            renderer.draw(canvas,line.displayStroke,matrix)
            if (line.role==StepRole.DISCARDED) discarded++
        }
        if (context) {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            val zoom = scale / (maxOf(w,h)/650f).coerceIn(1.2f,2.8f)
            drawRegions(canvas,regions,numbers,zoom,paint)
        }
        return RegionImage(bitmap,discarded)
    }
}

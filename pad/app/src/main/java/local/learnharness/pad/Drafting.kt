package local.learnharness.pad

import android.content.SharedPreferences
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import androidx.compose.runtime.*
import androidx.ink.brush.InputToolType
import androidx.ink.strokes.MutableStrokeInputBatch
import androidx.ink.strokes.Stroke
import kotlin.math.*

// Ordinary Ink strokes keep geometry compatible with the existing Room schema,
// lasso, eraser, clipboard and undo stack. Denser samples keep corners crisp.
fun geometryLine(trace: Trace, favorite: Favorite): Line {
    val type = if (favorite.type == Pen.MARK) Pen.MARK else Pen.MONO
    val batch = MutableStrokeInputBatch()
    var time = 0L
    fun add(p: Dot) {
        batch.add(InputToolType.STYLUS,p.x,p.y,time)
        time += 10
    }
    add(trace.first())
    for (i in 1 until trace.size) {
        val a = trace[i-1]
        val b = trace[i]
        val count = ceil(a.distance(b)/3f).toInt().coerceIn(1,1024)
        for (n in 1..count) add(a.mix(b,n.toFloat()/count))
    }
    return Line(type,Stroke(type.brush(favorite.argb,favorite.width),batch))
}

private enum class Drag { NONE, CREATE, START, END, SLIDE, EDGE, FOCUS }

class Drafting(private val board: InkBoard, private val prefs: SharedPreferences, private val surface: View) {
    private val density = surface.resources.displayMetrics.density
    var opened by mutableStateOf(false)
        private set
    var figure by mutableStateOf(Figure.FREE)
        private set
    var snap by mutableStateOf(prefs.getBoolean("snapAngle",true))
        private set
    var recognizeHold by mutableStateOf(prefs.getBoolean("recognize",true))
        private set
    var spacing by mutableIntStateOf(prefs.getInt("ticks",20))
        private set
    var magnification by mutableIntStateOf(prefs.getInt("zoomPane",3))
        private set
    var fit by mutableStateOf<Fit?>(null)
        private set
    private var focus = Dot(0f,0f)
    private var ruler: Edge? = null
    val drawingInk get() = drag == Drag.CREATE || drag == Drag.EDGE
    private var snappedAngle: Int? = null
    private var drag = Drag.NONE
    private var oldRuler: Edge? = null
    private var origin = Dot(0f,0f)
    private var drawing: Drawing = emptyList()
    private var favorite = Favorite.initial.first()
    private val raw = mutableListOf<Dot>()
    private var lastMove = Dot(0f,0f)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val teal = 0xff096958.toInt()
    private val hold = Runnable {
        if (raw.size >= 3 && recognizeHold && figure == Figure.FREE) {
            fit = recognize(raw,board.camera.scale,snap)
            if (fit != null) surface.invalidate()
        }
    }

    fun toggle() {
        if (opened) select(Figure.FREE)
        opened = !opened
    }
    fun select(value: Figure) {
        cancel()
        figure = value
        if (value != Figure.FREE) board.tool(Mode.WRITE)
        if (value == Figure.RULER || value == Figure.LENS) recenter()
        surface.invalidate()
    }
    fun recenter() {
        val c = board.camera
        val w = surface.width/density
        val h = surface.height/density
        focus = c.toPaper(w*.5f,h*.295f)
        ruler = Edge(c.toPaper(w*.2f,h*.45f),c.toPaper(w*.8f,h*.45f))
        surface.invalidate()
    }
    fun toggleSnap() { snap = !snap; prefs.edit().putBoolean("snapAngle",snap).apply() }
    fun toggleHold() { recognizeHold = !recognizeHold; prefs.edit().putBoolean("recognize",recognizeHold).apply() }
    fun ticks(n: Int) { spacing = n; prefs.edit().putInt("ticks",n).apply() }
    fun zoom(n: Int) {
        magnification = n
        prefs.edit().putInt("zoomPane",n).apply()
        surface.invalidate()
    }
    fun lens(): Lens? = if (figure != Figure.LENS) null else
        Lens(board.camera,surface.width/density,surface.height/density,magnification.toFloat(),focus)

    // Explicit tools consume the pen gesture. The lens uses the regular Ink renderer below its divider.
    fun begin(p: Dot, writing: Boolean, relocating: Boolean): Boolean {
        if (!relocating && (!writing || figure == Figure.FREE || figure == Figure.LENS)) return false
        val edge = ruler
        val zoom = board.camera.scale
        origin = p
        oldRuler = edge
        snappedAngle = null
        favorite = board.pens.current
        drag = when {
            relocating -> Drag.FOCUS
            figure != Figure.RULER || edge == null -> Drag.CREATE
            edge.a.distance(p)*zoom < 17 -> Drag.START
            edge.b.distance(p)*zoom < 17 -> Drag.END
            edge.side(p)*zoom in 14f..53f && edge.along(p) in 0f..edge.length -> Drag.SLIDE
            else -> Drag.EDGE
        }
        move(p)
        return true
    }

    fun move(p: Dot) {
        val e = oldRuler
        when (drag) {
            Drag.CREATE -> drawing = construct(figure,origin,p,snap,spacing.toFloat())
            Drag.FOCUS -> focus = p
            Drag.START, Drag.END -> if (e != null) {
                val fixed = if (drag == Drag.START) e.b else e.a
                val edge = Edge(fixed,p)
                val end = edge.snapped(snap)
                if (fixed.distance(end)*board.camera.scale > 60) {
                    val angle = edge.snapStep(snap)
                    if (angle != null && angle != snappedAngle) board.feedback.snap()
                    snappedAngle = angle
                    ruler = if (drag == Drag.START) Edge(end,fixed) else Edge(fixed,end)
                }
            }
            Drag.SLIDE -> if (e != null) {
                fun shift(q: Dot) = Dot(q.x+p.x-origin.x,q.y+p.y-origin.y)
                ruler = Edge(shift(e.a),shift(e.b))
            }
            Drag.EDGE -> if (e != null) drawing = construct(Figure.LINE,e.project(origin),e.project(p),false)
            Drag.NONE -> return
        }
        surface.invalidate()
    }
    fun finish(): List<Line> {
        val result = drawing.map { geometryLine(it, favorite) }
        drag = Drag.NONE
        drawing = emptyList()
        surface.invalidate()
        return result
    }

    fun track(p: Dot) {
        if (!recognizeHold || figure != Figure.FREE) return
        if (raw.isNotEmpty() && raw.last().distance(p)*board.camera.scale < .45f) return
        if (raw.isEmpty() || lastMove.distance(p)*board.camera.scale > 3f) {
            if (fit != null) { fit = null; surface.invalidate() }
            lastMove = p
            surface.removeCallbacks(hold)
            surface.postDelayed(hold,500L)
        }
        raw.add(p)
    }
    fun release(): Fit? {
        surface.removeCallbacks(hold)
        raw.clear()
        val result = fit
        fit = null
        if(result!=null) surface.invalidate()
        return result
    }
    fun cancel() {
        if (drag != Drag.NONE) ruler = oldRuler
        drag = Drag.NONE
        drawing = emptyList()
        release()
    }

    fun overlay(canvas: Canvas, zoom: Float) {
        if (figure == Figure.RULER) ruler?.let { drawRuler(canvas,it,zoom) }
        val corrected = fit
        if (drawing.isEmpty() && corrected == null) return
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        paint.strokeWidth = if (corrected != null) 2f/zoom else favorite.width
        paint.color = if (corrected != null) teal else favorite.argb
        for (trace in corrected?.let { listOf(it.trace) } ?: drawing) {
            path.rewind()
            path.moveTo(trace.first().x,trace.first().y)
            for (i in 1 until trace.size) path.lineTo(trace[i].x,trace[i].y)
            canvas.drawPath(path,paint)
        }
    }

    private fun drawRuler(canvas: Canvas, edge: Edge, zoom: Float) {
        canvas.save()
        canvas.translate(edge.a.x,edge.a.y)
        val degrees = Math.toDegrees(edge.angle.toDouble()).toFloat()
        canvas.rotate(degrees)
        canvas.scale(1/zoom,1/zoom)
        val len = edge.length*zoom
        paint.style = Paint.Style.FILL
        paint.color = 0xbee0f4ed.toInt()
        canvas.drawRoundRect(0f,0f,len,52f,5f,5f,paint)
        paint.color = teal
        paint.strokeWidth = 1f
        canvas.drawLine(0f,0f,len,0f,paint)
        val unit = (if (zoom < .75f) 20f else 5f)*zoom
        for (i in 1..(len/unit).toInt().coerceAtMost(2400)) {
            val x = unit*i
            canvas.drawLine(x,0f,x,if (i%4==0) 15f else 7f,paint)
        }
        paint.textSize = 13f
        paint.textAlign = Paint.Align.CENTER
        val info = if (len > 180f) "${degrees.roundToInt()}°   ·   ${edge.length.roundToInt()} dp" else "${degrees.roundToInt()}°"
        canvas.drawText(info,len/2,37f,paint)
        for (x in listOf(0f,len)) {
            paint.color = teal
            canvas.drawCircle(x,0f,8f,paint)
            paint.color = Color.WHITE
            canvas.drawCircle(x,0f,3f,paint)
        }
        canvas.restore()
    }

    fun frame(canvas: Canvas, lens: Lens) {
        canvas.save()
        canvas.scale(density,density)
        val rect = RectF(lens.x-lens.halfW,lens.y-lens.halfH,lens.x+lens.halfW,lens.y+lens.halfH)
        paint.style = Paint.Style.FILL
        paint.color = 0x101b9984
        canvas.drawRect(rect,paint)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 1.5f
        paint.color = teal
        canvas.drawRect(rect,paint)
        canvas.drawLine(0f,lens.divider,lens.width,lens.divider,paint)
        canvas.restore()
    }
}

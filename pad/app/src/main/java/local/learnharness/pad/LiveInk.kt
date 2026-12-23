package local.learnharness.pad

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import androidx.ink.authoring.InProgressStrokeId
import androidx.ink.strokes.StrokeInput
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.round

// Limit coordinate precision only on the preview wire, never in the Ink model or PNG.
private fun coord(value: Float) = round(value.toDouble()*100)/100

internal fun encodeLines(lines: Map<Long,Line>): JSONArray {
    val add = JSONArray()
    val point = StrokeInput()
    for ((id,line) in lines) {
        val points = JSONArray()
        val inputs = line.stroke.inputs
        for (i in 0 until inputs.size) {
            inputs.populate(i, point)
            points.put(coord(point.x))
            points.put(coord(point.y))
        }
        add.put(JSONArray().put(id).put(line.displayStroke.brush.colorIntArgb)
            .put(line.stroke.brush.size.toDouble()).put(points))
    }
    return add
}

// Main-thread samples use the same paper transform as Ink. Predictions stay on the tablet.
internal class LiveInk {
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(0,1,20,TimeUnit.SECONDS,ArrayBlockingQueue(32),
        { r -> Thread(r,"PadPreview").apply { isDaemon = true } }, ThreadPoolExecutor.DiscardPolicy())
    private class Channel(val token: String, val send: (JSONObject)->Unit)
    private var lastToken = ""
    private var sequence = 0L
    @Volatile private var channel: Channel? = null
    private var next = 0L
    private val strokes = mutableMapOf<InProgressStrokeId,Long>()
    private var active = 0L
    private var points = ArrayList<Double>()
    private var lastSample = 0L
    private var sampledAt = 0L
    private var color = 0
    private var width = 0f
    private val timer = Runnable { flush() }

    fun subscribe(token: String, send: (JSONObject)->Unit) {
        if (channel?.token == token) return
        stop()
        if (lastToken != token) { lastToken = token; sequence = 0 }
        if (token.isNotEmpty()) channel = Channel(token,send)
    }

    fun stop() {
        channel = null
        strokes.clear()
        points.clear()
        active = 0L
        main.removeCallbacks(timer)
    }

    private fun publish(payload: ()->JSONObject) {
        val target = channel ?: return
        val seq = ++sequence
        worker.execute {
            if (channel === target) {
                val event = payload().put("stream",target.token).put("serial",seq)
                if (channel === target) target.send(event)
            }
        }
    }

    fun begin(id: InProgressStrokeId, pen: Favorite, p: Dot, time: Long) {
        if (channel == null) return
        active = ++next
        strokes[id] = active
        color = pen.argb
        width = pen.width
        append(p,time)
        flush()
    }

    private fun append(point: Dot, time: Long) {
        if (points.isEmpty()) {
            sampledAt = System.currentTimeMillis() - (SystemClock.uptimeMillis()-time)
            main.postDelayed(timer,16)
        }
        lastSample = time
        points.add(coord(point.x))
        points.add(coord(point.y))
    }

    fun samples(e: MotionEvent, i: Int, camera: Camera, density: Float, end: Boolean) {
        if (active == 0L) return
        for (h in 0 until e.historySize) {
            if (e.getHistoricalEventTime(h)-lastSample < 4) continue
            append(camera.toPaper(e.getHistoricalX(i,h)/density,e.getHistoricalY(i,h)/density),
                e.getHistoricalEventTime(h))
        }
        if (end || e.eventTime-lastSample >= 4)
            append(camera.toPaper(e.getX(i)/density,e.getY(i)/density),e.eventTime)
        if (end) { flush(); active = 0L }
    }

    private fun flush() {
        main.removeCallbacks(timer)
        if (points.isEmpty()) return
        val batch = points
        points = ArrayList()
        val id = active
        val ink = color
        val size = width
        val at = sampledAt
        publish { JSONObject().put("stroke",id).put("color",ink).put("width",size.toDouble())
            .put("at",at).put("points",JSONArray(batch)) }
    }

    fun cancel(id: InProgressStrokeId) {
        val stroke = strokes.remove(id) ?: return
        main.removeCallbacks(timer)
        points.clear()
        active = 0L
        publish { JSONObject().put("clear",stroke) }
    }

    fun changed(id: InProgressStrokeId?, edit: Edit<Line>, count: Int, base: String, version: String, roles: RoleCounts) {
        if (channel == null) return
        val stroke = id?.let { strokes.remove(it) }
        publish { JSONObject().put("clear",stroke).put("base",base).put("version",version)
            .put("count",count).put("roles",roles.json()).put("remove",JSONArray(edit.removed.keys)).put("add",encodeLines(edit.added)) }
    }
}

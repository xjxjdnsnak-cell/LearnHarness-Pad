package local.learnharness.pad

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.util.Base64
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.min

private class Section(val role: StepRole, val lines: List<Line>, figure: QuestionFigure?) {
    val box = RectF().apply {
        for (line in lines) line.bounds?.let { union(it.xMin,it.yMin,it.xMax,it.yMax) }
        figure?.let { union(it.rect) }
        inset(-16f,-16f)
    }
    val scale = min(3f,2352f/box.width())
    val accent = when(role) {
        StepRole.FINAL -> 0xff294e88.toInt()
        StepRole.DRAFT -> 0xff315986.toInt()
        StepRole.DISCARDED -> 0xff994630.toInt()
    }
    fun detail(hasFinal: Boolean) = when(role) {
        StepRole.FINAL -> "学习者采用的解法"
        StepRole.DRAFT -> if (hasFinal) "探索过程" else "结合本次作答判断采用的步骤"
        StepRole.DISCARDED -> "已放弃的步骤，不属于最终解法"
    }
}

// Keep the original paper coordinates within each section, even when two methods overlap.
// All headings are rasterized into the same attachment, so they survive image-only delivery.
internal fun solutionSheet(lines: Collection<Line>, figure: QuestionFigure?, roles: RoleCounts): String {
    val sections=StepRole.entries.mapNotNull { role ->
        val group=lines.filter { it.role==role }
        if (group.isEmpty()) null else Section(role,group,figure)
    }
    val heightSum=sections.sumOf { (it.box.height()*it.scale).toDouble() }.toFloat()
    val fit=min(1f,3000f/heightSum)
    check(sections.all { it.scale*fit >= .12f }) { "笔迹间距过大，请把分散的笔迹移近后再提交" }
    val width=maxOf(900,ceil(sections.maxOf { it.box.width()*it.scale*fit }).toInt()+48)
    val height=sections.sumOf { ceil(it.box.height()*it.scale*fit).toInt()+88 }
    val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    val renderer=CanvasStrokeRenderer.create()
    // Photographic backgrounds can dominate the PNG budget. Re-render from vectors at a
    // smaller scale instead of dropping a section or silently cutting off the page.
    for (ratio in listOf(1f,.75f,.55f,.40f)) {
        val bitmap=Bitmap.createBitmap(ceil(width*ratio).toInt(),ceil(height*ratio).toInt(),Bitmap.Config.ARGB_8888)
        try {
            val canvas=Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            canvas.scale(ratio,ratio)
            var y=0f
            for (part in sections) {
                paint.color=0xffeff3fa.toInt()
                canvas.drawRect(0f,y,width.toFloat(),y+70f,paint)
                paint.color=part.accent
                canvas.drawRect(0f,y,10f,y+70f,paint)
                paint.textSize=32f
                paint.isFakeBoldText=true
                canvas.drawText("${part.role.label} · ${part.lines.size} 笔",28f,y+47f,paint)
                paint.isFakeBoldText=false
                paint.textSize=26f
                canvas.drawText(part.detail(roles.final>0),375f,y+46f,paint)
                y+=78f
                val scale=part.scale*fit
                val offsetX=(width-part.box.width()*scale)/2-part.box.left*scale
                val transform=Matrix().apply { setScale(scale,scale); postTranslate(offsetX,y-part.box.top*scale) }
                canvas.save()
                canvas.concat(transform)
                figure?.draw(canvas)
                val screen=Matrix(transform).apply { postScale(ratio,ratio) }
                for (line in part.lines) renderer.draw(canvas,line.stroke,screen)
                canvas.restore()
                y+=ceil(part.box.height()*scale)+10f
            }
            val bytes=ByteArrayOutputStream()
            check(bitmap.compress(Bitmap.CompressFormat.PNG,100,bytes))
            if (bytes.size()<=4_000_000) return Base64.encodeToString(bytes.toByteArray(),Base64.NO_WRAP)
        } finally { bitmap.recycle() }
    }
    error("手写稿过大，请精简后再提交")
}

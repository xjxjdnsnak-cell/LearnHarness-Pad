package local.learnharness.pad

import android.graphics.Matrix
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.ink.rendering.android.canvas.CanvasStrokeRenderer

// Only the most recently exited problem is retained. Its already decoded
// figure and immutable Ink strokes can be drawn without creating a new PNG.
internal class OriginalPage(val draft:NoteDraft,val figure:QuestionFigure?,val paper:Paper,val printed:PaperQuestion)

internal fun NoteDraft.forCorrection(turnsEnabled:Boolean,discarded:Boolean):NoteDraft {
    val src=requireNotNull(source)
    val contents=listOf(if(answer.isNotBlank())"**答案** $answer" else "",
        if(turnsEnabled) turns else "").filter(String::isNotBlank).joinToString("\n\n")
    val copy=Note(title="订正 · "+note.title,project=note.project,body=contents)
    val question=NoteSource(copy.uid,src.prompt,src.feedback,src.imageId,src.image)
    val lines=if(discarded) ink else ink.filterValues { it.role!=StepRole.DISCARDED }
    return NoteDraft(copy,question,lines,camera,refs=if(turnsEnabled)refs else "",origin=origin)
}

@Composable
internal fun OriginalPaper(page:OriginalPage,locked:Boolean,fit:Boolean=false) {
    var view by remember(page) { mutableStateOf(page.draft.camera ?: Camera()) }
    var home by remember(page) { mutableStateOf(view) }
    val renderer=remember { CanvasStrokeRenderer.create() }
    val matrix=remember { Matrix() }
    val grid=remember { Paint().apply { color=0xffdee4ee.toInt();strokeWidth=1.5f } }
    // There is no ink input, eraser or history for this surface. Only two
    // fingers can change its temporary viewport, never the current problem's.
    var center by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().padding(horizontal=22.dp),verticalAlignment=Alignment.CenterVertically) {
            val title=if(page.printed.number.isNotBlank())page.printed.title else if(fit)"本题" else "上题"
            Text(title+"草稿",Modifier.weight(1f),fontSize=16.sp)
            ZoomControls(view.scale,{view=home}) {
                view=view.gesture(center.x,center.y,center.x,center.y,it)
            }
        }
        val density=androidx.compose.ui.platform.LocalDensity.current.density
        Canvas(Modifier.fillMaxWidth().weight(1f).onSizeChanged {
            center=androidx.compose.ui.geometry.Offset(it.width/(2*density),it.height/(2*density))
            if(fit && it.width>0 && it.height>0) {
                val bounds=page.draft.ink.values.mapNotNull { line->line.bounds }
                if(bounds.isNotEmpty()) {
                    home=reviewCamera(it.width/density,it.height/density,
                        bounds.minOf { box->box.xMin },bounds.minOf { box->box.yMin },
                        bounds.maxOf { box->box.xMax },bounds.maxOf { box->box.yMax })
                    view=home
                }
            }
        }.clipToBounds().semantics {
            contentDescription=(if(fit)"历史手写原稿" else "上一题手写原稿")+"，只读，"+page.draft.ink.size+" 笔"
        }.pointerInput(page,locked) {
            awaitPointerEventScope {
                while(true) {
                    val points=awaitPointerEvent().changes
                    if(!locked && points.size==2 && points.all {
                            it.type==PointerType.Touch && it.pressed && it.previousPressed
                        }) {
                        val (a,b)=points
                        val from=(a.previousPosition+b.previousPosition)/(2f*density)
                        val to=(a.position+b.position)/(2f*density)
                        val before=(a.previousPosition-b.previousPosition).getDistance()
                        if(before>1f)view=view.gesture(from.x,from.y,to.x,to.y,(a.position-b.position).getDistance()/before)
                    }
                    points.forEach { it.consume() }
                }
            }
        }) {
            val c=view
            val canvas=drawContext.canvas.nativeCanvas
            drawBackground(canvas,c,page.paper,grid,density,size.width.toInt(),size.height.toInt())
            matrix.setScale(density*c.scale,density*c.scale)
            matrix.postTranslate(density*c.dx,density*c.dy)
            val left=-c.dx/c.scale
            val top=-c.dy/c.scale
            val right=left+size.width/density/c.scale
            val bottom=top+size.height/density/c.scale
            canvas.save()
            try {
                canvas.concat(matrix)
                page.figure?.draw(canvas)
                for(line in page.draft.ink.values) {
                    val b=line.bounds
                    if(b!=null && (b.xMax<left || b.xMin>right || b.yMax<top || b.yMin>bottom))continue
                    renderer.draw(canvas,line.displayStroke,matrix)
                }
            } finally { canvas.restore() }
        }
    }
}

internal fun drawBackground(canvas:android.graphics.Canvas,c:Camera,paper:Paper,grid:Paint,
                            density:Float,width:Int,height:Int) {
    canvas.drawColor(0xfffffefb.toInt())
    if (paper == Paper.DOTS) {
        var step=24f*density*c.scale
        while(step<10*density) step*=2
        var y=c.dy*density%step
        while(y<height){
            var x=c.dx*density%step
            while(x<width){canvas.drawCircle(x,y,.85f*density,grid);x+=step}
            y+=step
        }
    } else if (paper != Paper.PLAIN) {
        val gap = (if (paper == Paper.GRID) 20 else 32) * density * c.scale
        var y = c.dy * density % gap
        while (y < height) { canvas.drawLine(0f, y, width.toFloat(), y, grid); y += gap }
        if (paper == Paper.GRID) {
            var x = c.dx * density % gap
            while (x < width) { canvas.drawLine(x, 0f, x, height.toFloat(), grid); x += gap }
        }
    }
}

package local.learnharness.pad

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.unit.dp

/** Render the actual favorite, including custom colours and pressure nib. */
@Composable
internal fun PenIllustration(pen:Favorite?) {
    val color=if(pen==null)Color(0xffb1b8c4) else Color(pen.rgb)
    Canvas(Modifier.size(40.dp,48.dp)) {
        scale(size.width/40,pivot=Offset.Zero) {
            val edge=lerp(color,Color.Black,.28f)
            val light=lerp(color,Color.White,.47f)
            val outline=Stroke(.8f)
            fun barrel(x:Float,y:Float) {
                val paint=Brush.horizontalGradient(
                    listOf(edge,color,light,color,color,edge),startX=x,endX=40-x)
                drawRect(paint,Offset(x,y),Size(40-2*x,48-y))
                drawLine(edge,Offset(x,y),Offset(40-x,y),.8f)
                drawLine(Color.White.copy(alpha=.65f),Offset(x,y+1),Offset(40-x,y+1),.8f)
            }
            when(pen?.type) {
                null, Pen.ERASER -> {
                    drawRoundRect(Color(0xfff4b0a5),Offset(9f,15f),Size(22f,24f),CornerRadius(4f))
                    drawRoundRect(Color(0xffaa685e),Offset(9f,15f),Size(22f,24f),CornerRadius(4f),style=outline)
                    barrel(8.5f,32f)
                    for(y in listOf(35f,38f))drawLine(edge,Offset(9f,y),Offset(31f,y),.9f)
                }
                Pen.MARK -> {
                    val tip=Path().apply {
                        moveTo(13f,19f);lineTo(26f,12f);lineTo(28f,29f);lineTo(13f,29f);close()
                    }
                    drawPath(tip,light)
                    drawPath(tip,edge,style=outline)
                    drawLine(edge,Offset(13f,20f),Offset(26f,13f),3f)
                    drawRoundRect(Color(0xff394052),Offset(11f,24f),Size(18f,12f),CornerRadius(3f))
                    barrel(8f,32f)
                    for(y in listOf(40f,43f))drawLine(edge,Offset(12f,y),Offset(28f,y),.8f)
                }
                else -> {
                    val pressure=pen.type==Pen.INK
                    val tip=Path().apply {
                        moveTo(11f,31f);lineTo(18.6f,11f);lineTo(21.4f,11f);lineTo(29f,31f);close()
                    }
                    drawLine(edge,Offset(20f,5f),Offset(20f,13f),2.6f,androidx.compose.ui.graphics.StrokeCap.Round)
                    drawPath(tip,Brush.horizontalGradient(listOf(edge,light,color,edge),11f,29f))
                    drawPath(tip,edge,style=outline)
                    val point=Path().apply {
                        moveTo(15.8f,18f);lineTo(18.6f,9f);lineTo(21.4f,9f);lineTo(24.2f,18f);close()
                    }
                    drawPath(point,color)
                    if(pressure)drawLine(light,Offset(20f,9f),Offset(20f,20f),1.2f)
                    drawRoundRect(edge,Offset(11f,26f),Size(18f,9f),CornerRadius(3f))
                    barrel(10.5f,30f)
                }
            }
        }
    }
}

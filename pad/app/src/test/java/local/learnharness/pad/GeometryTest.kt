package local.learnharness.pad

import kotlin.math.*
import org.junit.Assert.*
import org.junit.Test

class GeometryTest {
    private val a = Dot(12f,20f)
    private val b = Dot(130f,125f)

    @Test fun rulerProjectionClampsAndSnapsOnlyNearbyAngles() {
        val tip = Edge(a,Dot(120f,21f)).snapped(true)
        assertEquals(a.y,tip.y,.001f)
        assertEquals(21f,Edge(a,Dot(120f,21f)).snapped(false).y,.001f)
        val off = Dot(120f,31f)
        assertEquals(off,Edge(a,off).snapped(true))
        val e = Edge(a,Dot(112f,20f))
        assertEquals(e.b,e.project(Dot(152f,100f)))
        assertEquals(Dot(60f,20f),e.project(Dot(60f,33f)))
        val diagonal = Edge(a,Dot(110f,119f)).snapped(true)
        assertEquals(diagonal.x-a.x,diagonal.y-a.y,.001f)
    }

    @Test fun shapeBoundsAndClosuresAreIndependentOfDragDirection() {
        for (f in listOf(Figure.OVAL,Figure.RECT,Figure.TRIANGLE)) {
            val trace = construct(f,b,a).single()
            assertTrue(trace.first().distance(trace.last()) < .001f)
            val area = Area.of(trace)
            assertEquals(a.x,area.left,.04f)
            assertEquals(b.y,area.bottom,.04f)
        }
        val circle = construct(Figure.CIRCLE,a,b).single()
        assertTrue(circle.all { abs(a.distance(it)-a.distance(b)) < .01f })
        assertTrue(construct(Figure.LINE,a,a).isEmpty())
    }

    @Test fun arrowDashesAndAxisTicks() {
        val dash = construct(Figure.DASH,a,b,false)
        assertTrue(dash.size > 3)
        assertTrue(dash.last().last().distance(b) < .001f)
        val arrow = construct(Figure.ARROW,a,b,false)
        assertEquals(b,arrow[1][1])
        val graph = construct(Figure.AXES,a,b,spacing = 20f)
        assertEquals(4+2*(5+4),graph.size)
        assertTrue(graph[0].last().x > a.x)
        assertTrue(graph[2].last().y < a.y)
        assertTrue(construct(Figure.AXES,a,b,spacing = 40f).size < graph.size)
    }

    @Test fun recognizesHeldStrokesButNotDotsOrWaves() {
        val line = List(60) { Dot(it.toFloat(),12f+sin(it*.2f)) }
        assertEquals(Figure.LINE,recognize(line,1f,true)?.figure)
        assertNull(recognize(line.take(14),1f,true))
        assertNull(recognize(List(80) { Dot(it.toFloat(),10*sin(it*.18f)) },1f,true))
        for (f in listOf(Figure.CIRCLE,Figure.RECT,Figure.TRIANGLE,Figure.OVAL)) {
            val trace = construct(f,a,Dot(156f,112f)).single()
            val samples = trace.zipWithNext().flatMap { (p,q) ->
                List(10) { i -> p.mix(q,i*.1f) }
            } + trace.last()
            assertEquals(f,recognize(samples,1f,true)?.figure)
        }
    }

    @Test fun lensUsesSameWorldCoordinatesAtAllZoomLevels() {
        for (scale in listOf(.25f,1f,5f)) for (z in 2..4) {
            val camera = Camera(scale,-23f,13f)
            val lens = Lens(camera,800f,600f,z.toFloat(),Dot(-200f,800f))
            val upper = camera.toPaper(lens.x+12f,lens.y-5f)
            val lower = lens.magnified.toPaper(lens.cx+12*z,lens.cy-5*z)
            assertTrue(upper.distance(lower) < .001f)
            assertTrue(lens.x >= lens.halfW && lens.y+lens.halfH <= lens.divider+.001f)
        }
    }
}

package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class PathsTest {
    @Test fun partialEraserCutsBetweenSamplesAndInterpolatesPressure() {
        val line = listOf(Dot(0f, 0f, 0, .2f), Dot(100f, 0f, 100, .8f))
        val parts = cut(line, Dot(50f, 0f), 10f)!!
        assertEquals(2, parts.size)
        assertEquals(40f, parts[0].last().x, .001f)
        assertEquals(60L, parts[1].first().ms)
        assertEquals(.56f, parts[1].first().pressure, .001f)
        assertNull(cut(line, Dot(50f, 10f), 10f))
        assertTrue(cut(line, Dot(50f, 0f), 60f)!!.isEmpty())
        assertTrue(cut(line.take(1), Dot(1f, 0f), 2f)!!.isEmpty())
    }

    @Test fun undoReplacingSameIdRestoresOriginalAndRemovesFragments() {
        val h = History(mapOf(1L to "x", 2L to "y"))
        h.edit(Edit(mapOf(1L to "left", 3L to "right"), mapOf(1L to "x")))
        assertEquals(listOf("left","y","right"),h.visible.values.toList())
        h.undo()
        assertEquals(listOf("x","y"),h.visible.values.toList())
        h.redo()
        assertEquals("right",h.visible[3L])
    }

    @Test fun concaveLassoExcludesNotch() {
        val poly = listOf(Dot(0f,0f), Dot(10f,0f), Dot(10f,10f), Dot(5f,5f), Dot(0f,10f))
        assertTrue(enclosed(Dot(3f,3f),poly))
        assertFalse(enclosed(Dot(5f,9f),poly))
        assertFalse(enclosed(Dot(11f,2f),poly))
    }

    @Test fun onlyRapidRepeatedReversalsCanErase() {
        val zigzag = List(12) { Dot((it%2)*40f, it*2f, it*20L) }
        assertTrue(isScribble(zigzag,16f))
        assertFalse(isScribble(zigzag.map { it.copy(ms = it.ms*10) },16f))
        assertFalse(isScribble(zigzag.map { it.copy(y = 0f) },16f))
        assertFalse(isScribble(zigzag.mapIndexed { i,p -> p.copy(x = i*3f) },16f))
    }

    @Test fun pressureIsBoundedAndRespondsToSettings() {
        fun f(raw: Float, curve: Float, speed: Float = 0f) = tunedPressure(raw,1f,curve,speed,.5f,0f)
        assertEquals(1f,f(3f,1f),.0001f)
        assertTrue(f(.5f,.55f) > f(.5f,1.75f))
        assertTrue(f(.7f,1f) > f(.7f,1f,.5f))
        assertEquals(.8f,f(-.5f,1f),.0001f)
    }
}

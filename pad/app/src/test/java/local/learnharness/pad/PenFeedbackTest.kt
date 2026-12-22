package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*

class PenFeedbackTest {
    @Test fun onlyRealMotionWithPressureCreatesFriction() {
        val m = PenMotion()
        m.reset(1f,1f,100)
        assertEquals(0f,m.update(1f,1f,110,1f))
        assertEquals(0f,m.update(15f,1f,110,.4f))
        assertEquals(0f,m.update(21f,1f,130,0f))
        assertEquals(0f,m.update(30f,1f,300,.4f))
        assertTrue(m.update(40f,1f,312,.4f) > 0f)
    }
    @Test fun pressureAndVelocityControlTheLevelWithinBounds() {
        fun level(dx: Float,p: Float) = PenMotion().run {
            reset(0f,0f,10)
            update(dx,0f,20,p)
        }
        assertTrue(level(8f,.4f) > level(2f,.4f))
        assertTrue(level(8f,.7f) > level(8f,.1f))
        assertEquals(1f,level(300f,2f))
    }
    @Test fun textureIsSilentAtRestAndFadesAfterLift() {
        val tone = PaperTexture()
        val out = ShortArray(240)
        tone.render(out,0f,.4f)
        assertTrue(out.all { it == 0.toShort() })
        tone.render(out,.35f,.6f)
        assertTrue(out.any { abs(it.toInt()) > 100 })
        repeat(6) { tone.render(out,0f,0f) }
        assertTrue(out.all { it == 0.toShort() })
    }
    @Test fun pressureChangesTextureAtConstantGainWithoutClipping() {
        val light = PaperTexture()
        val heavy = PaperTexture()
        val a = ShortArray(48000)
        val b = ShortArray(48000)
        light.render(a,1f,1f,.1f)
        heavy.render(b,1f,1f,1f)
        assertTrue(b.all { abs(it.toInt()) < 30000 })
        assertTrue(b.sumOf { abs(it.toInt()) } > a.sumOf { abs(it.toInt()) })
    }

    @Test fun slowStrokesHaveDistinctGrainsAtConstantPressure() {
        val sound = PaperTexture()
        val pcm = ShortArray(240)
        val envelopes = List(200) {
            sound.render(pcm,.5f,.12f,.6f)
            pcm.sumOf { abs(it.toInt()) }
        }.sorted()
        assertTrue(envelopes[180] > envelopes[20] * 2)
        assertTrue(envelopes[20] > 0)
    }

    @Test fun angleOnlyGivesAFeedbackTargetInsideASnapZone() {
        val start = Dot(0f,0f)
        assertEquals(0, Edge(start,Dot(100f,1f)).snapStep(true))
        assertEquals(1, Edge(start,Dot(100f,27f)).snapStep(true))
        assertNull(Edge(start,Dot(100f,12f)).snapStep(true))
        assertNull(Edge(start,Dot(100f,1f)).snapStep(false))
    }
}

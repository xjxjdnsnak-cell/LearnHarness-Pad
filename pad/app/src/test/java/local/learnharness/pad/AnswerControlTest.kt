package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class AnswerControlTest {
    @Test fun confidenceRequiresAVisibleFreshTicketAndAcceptsZero() {
        val c = ConfidenceControl()
        c.sync("q1",50)
        c.select(10)
        assertNull(c.pending)
        c.select(0)
        assertEquals(0,c.sync("q1",50,10L))
        assertNull(c.sync("q1",50,11L))
        assertNull(c.sync("q2",0))
        assertEquals(0,c.value)
        assertNull(c.pending)
        c.select(100)
        assertNull(c.sync("q3",30))
        assertNull(c.pending)
        c.select(90)
        c.reset()
        assertNull(c.sync("q3",30))
        c.sync("q4",null)
        assertNull(c.value)
    }

    @Test fun predictionsMustFollowTravelWithoutLeapingPastSmallSymbols() {
        assertTrue(usePrediction(3f,1f,4f,1f,2f))
        assertFalse(usePrediction(1f,0f,-1f,0f,2f))
        assertFalse(usePrediction(.3f,.1f,5f,1f,2f))
        assertFalse(usePrediction(0f,0f,.1f,0f,2f))
        assertFalse(usePrediction(15f,0f,21f,0f,2f))
    }

    @Test fun steadyModeBoundsLagAndReleasesCornersAndEnds() {
        assertTrue(steadyWeight(.4f,5L,false,false)>0)
        assertTrue(steadyWeight(2f,12L,false,false)*2f <= .32f)
        assertEquals(0f,steadyWeight(6f,4L,false,false))
        assertEquals(0f,steadyWeight(.2f,4L,true,false))
        assertEquals(0f,steadyWeight(.2f,4L,false,true))
        assertEquals(0f,steadyWeight(.2f,0L,false,false))
    }

    private val a = AnswerControl()
    private val host = Choices("first",4,true,setOf(1),true)

    @Test fun lastStrokeWaitsForLocalSaveButNeverForReconnect() {
        val a=AnswerControl()
        a.sync(host,true)
        a.tap(host.token,-1)
        a.tap(host.token,-1)
        assertNull(a.sync(host,false))
        assertEquals(-1,a.sync(host,true))
        assertNull(a.sync(host,true))
        a.cancelQueued()
        a.cancel()
        assertTrue(a.uncertain)
        assertFalse(a.notSent)
        a.reset()
        a.sync(host,true)
        a.tap(host.token,-1)
        a.cancel()
        assertTrue(a.notSent)
        assertNull(a.sync(host,true))
        a.tap(host.token,-1)
        a.cancelQueued()
        assertTrue(a.notSent)
        assertNull(a.sync(host,true))
    }

    @Test fun emitsOnceAndWaitsForDesktop() {
        a.sync(host,true)
        a.tap("first",2)
        a.tap("first",0)
        assertEquals(2,a.sync(host,true))
        assertNull(a.sync(host,true))
        a.sync(host.copy(token="next",selected=setOf(1,2)),true)
        assertNull(a.pending)
        a.tap("first",0)
        assertNull(a.pending)
    }

    @Test fun neverSubmitsAfterChangeOrDisconnect() {
        a.sync(host,true)
        a.tap("first",-1)
        assertNull(a.sync(host,false))
        assertNull(a.sync(host.copy(token="new"),true))
        a.tap("new",-1)
        a.cancel()
        assertNull(a.sync(host,true))
        a.tap("first",-1)
        assertEquals(-1,a.sync(host,true))
        a.confirm()
        a.tap("first",-1)
        assertNull(a.pending)
    }

    @Test fun unconfirmedSubmissionsNeverReplay() {
        a.sync(host,true)
        a.tap(host.token,-1)
        assertEquals(-1,a.sync(host,true,0))
        assertNull(a.sync(host,true,8_000_000_000L))
        assertTrue(a.uncertain)
        a.tap(host.token,-1)
        assertNull(a.pending)
        a.confirm()
        assertTrue(a.accepted)
        assertFalse(a.uncertain)
    }

    @Test fun ticketReplacementAfterSendingIsNotAReceipt() {
        a.sync(host,true)
        a.tap(host.token,-1)
        assertEquals(-1,a.sync(host,true))
        a.sync(host.copy(token="another"),true)
        assertTrue(a.uncertain)
        assertFalse(a.accepted)
        a.reset()
        assertFalse(a.uncertain)
    }

    @Test fun emptyOrLockedAnswersCannotSubmit() {
        a.sync(host.copy(selected=emptySet()),true)
        a.tap("first",-1)
        assertNull(a.pending)
        a.sync(host.copy(ready=false),true)
        a.tap("first",-1)
        a.tap("first",4)
        assertNull(a.pending)
    }
}

package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class AnswerControlTest {
    private val a = AnswerControl()
    private val host = Choices("first",4,true,setOf(1),true)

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

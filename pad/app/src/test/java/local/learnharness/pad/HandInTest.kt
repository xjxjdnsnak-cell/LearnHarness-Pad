package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class HandInTest {
    private val draft=HandIn("page1","tap1","pencil-19",176,"pending")
    @Test fun cannotConfirmAStalePageOrDifferentInk() {
        val ok=draft.copy(state="accepted")
        listOf(ok.copy(page="page2"),ok.copy(id="tap2"),ok.copy(count=175),
            ok.copy(version="pencil-18"),ok.copy(state="received")).forEach {
            assertEquals(draft,draft.settle(it))
        }
        assertEquals(ok,draft.settle(ok))
    }
    @Test fun disconnectIsNotRefusalAndTerminalDecisionsDoNotFlip() {
        val no=draft.copy(state="unsent")
        val ok=draft.copy(state="accepted")
        assertEquals(draft,draft.settle(draft.copy(state="disconnected")))
        assertEquals(no,draft.settle(no))
        assertEquals(no,no.settle(ok))
        assertEquals(ok,ok.settle(no))
    }
}

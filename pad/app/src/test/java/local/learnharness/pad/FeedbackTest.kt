package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class FeedbackTest {
    private val state = FeedbackState()
    private val start = Feedback("a","r1","第一步","streaming",null)
    private val done = Feedback("a","r2","全部讲解","done","next-b")

    @Test fun onlyCompletesOnRequestedQuestion() {
        state.update(start)
        state.advance("next-b")
        assertNull(state.request)
        state.update(done)
        state.advance("other")
        assertNull(state.request)
        state.advance("next-b")
        assertEquals("next-b",state.request)
        state.update(done.copy(next="next-c"))
        assertNull(state.request)
    }

    @Test fun disconnectCancelsNavigationButKeepsTextAndSwitchRetainsOneReply() {
        state.update(done)
        state.advance("next-b")
        state.cancel()
        assertNull(state.request)
        assertEquals(done,state.current)
        state.switchPage()
        assertNull(state.current)
        assertEquals(done,state.previous)
        state.update(start)
        state.switchPage()
        assertEquals(start,state.previous)
        state.reset()
        assertNull(state.previous)
    }

    @Test fun aSubmittedPageWithNoLectureStillHasAReviewEntry() {
        val accepted = done.copy(text="")
        state.update(accepted)
        state.switchPage()
        assertEquals(accepted,state.previous)
        assertNull(state.current)
        state.switchPage()
        assertNull(state.previous)
    }
}

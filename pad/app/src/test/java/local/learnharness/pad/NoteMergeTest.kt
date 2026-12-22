package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class NoteMergeTest {
    private val original = Note(title="微积分",project="one",count=7,body="a")

    @Test fun concurrentInkAndDesktopChangesCombine() {
        val tablet=original.copy(count=12,project="two",favorite=true).changed()
        val (merged,copy)=mergeNotes(tablet,original,original.copy(title="极限",body="b"))
        assertNull(copy)
        assertEquals(tablet.copy(title="极限",body="b"),merged)
    }

    @Test fun conflictingTextForksOnlyOnceAndIncludesIndependentChanges() {
        val current=original.copy(body="a1",tags="期末").changed()
        val (merged,copy)=mergeNotes(current,original,original.copy(body="a2",project="three"))
        assertEquals("a1",merged.body)
        assertEquals("three",merged.project)
        assertEquals("a2",copy!!.body)
        assertNotEquals(original.uid,copy.uid)
        assertEquals("期末",copy.tags)
        assertEquals(7,copy.count)
        assertNull(mergeNotes(current,original,original.copy(body="a1")).second)
    }

    @Test fun trashVersusInkPreservesBoth() {
        val (live,trash)=mergeNotes(original.copy(count=8).changed(),original,original.copy(trash=true))
        assertFalse(live.trash)
        assertEquals(8,live.count)
        assertTrue(trash!!.trash)
        assertNull(mergeNotes(original,original,original.copy(trash=true)).second)
    }

    @Test fun editWhileRemoteDeletesPreservesLiveText() {
        val (trash,live)=mergeNotes(original.copy(trash=true).changed(),original,original.copy(body="new"))
        assertTrue(trash.trash)
        assertFalse(live!!.trash)
        assertEquals("new",live.body)
    }
}

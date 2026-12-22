package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class StepRoleTest {
    private val initial = mapOf(1L to StepRole.DRAFT,2L to StepRole.FINAL,3L to StepRole.DRAFT)
    private val history = History(initial)
    private var counts = RoleCounts().change(Edit(added=initial)) { it }

    private fun track(edit: Edit<StepRole>?) {
        counts=counts.change(checkNotNull(edit)) { it }
        assertEquals(RoleCounts().change(Edit(added=history.visible)) { it },counts)
    }

    @Test fun reclassifySubsetUndoAndRedo() {
        val edit=markSteps(initial.filterKeys { it!=3L },StepRole.DISCARDED,{it}) { _,role -> role }!!
        track(history.edit(edit))
        assertEquals(RoleCounts(1,0,2),counts)
        assertEquals(initial.keys.toList(),history.visible.keys.toList())
        track(history.undo())
        assertEquals(initial,history.visible)
        track(history.redo())
        assertEquals(RoleCounts(1,0,2),counts)
    }

    @Test fun unchangedSelectionIsNotAnEdit() {
        val selected=initial.filterKeys { it!=2L }
        assertNull(markSteps(selected,StepRole.DRAFT,{it}) { _,role -> role })
        val edit=markSteps(initial,StepRole.FINAL,{it}) { _,role -> role }!!
        assertEquals(selected.keys,edit.removed.keys)
        track(history.edit(edit))
        assertEquals(RoleCounts(0,3,0),counts)
    }

    @Test fun splitEraseAndClear() {
        track(history.edit(Edit(mapOf(2L to StepRole.FINAL,4L to StepRole.FINAL),mapOf(2L to StepRole.FINAL))))
        assertEquals(RoleCounts(2,2,0),counts)
        track(history.edit(Edit(removed=history.visible.toMap())))
        assertEquals(RoleCounts(),counts)
        track(history.undo())
        track(history.undo())
        assertEquals(RoleCounts(2,1,0),counts)
    }
}

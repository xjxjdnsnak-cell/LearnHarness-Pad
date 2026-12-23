package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class HistoryTest {
    @Test fun drawingTailKeepsGapsAndUndoOrder() {
        val h=History(mapOf(2L to "a",7L to "b",12L to "c"))
        assertEquals(listOf("b","c"),h.after(2).values.toList())
        h.edit(Edit(removed=mapOf(7L to "b")))
        assertEquals(listOf("c"),h.after(2).values.toList())
        h.undo()
        assertEquals(listOf("b","c"),h.after(2).values.toList())
        assertTrue(h.after(12).isEmpty())
    }

    @Test fun undoRestoresOrderAndBranches() {
        val h = History(mapOf(1L to "a", 2L to "b"))
        h.edit(Edit(removed = mapOf(1L to "a")))
        assertEquals(listOf("b"), h.visible.values.toList())
        assertEquals(mapOf(1L to "a"), h.undo()?.added)
        assertEquals(listOf("a", "b"), h.visible.values.toList())
        h.redo()
        h.edit(Edit(removed = h.visible.toMap()))
        assertTrue(h.visible.isEmpty())
        h.undo()
        assertTrue(h.canRedo)
        h.edit(Edit(added = mapOf(3L to "c")))
        assertNull(h.redo())
        assertEquals(listOf("b", "c"), h.visible.values.toList())
    }

    @Test fun changingHeadersAndReturningToAQuestionPreserveScreenCoordinates() {
        val camera = Camera(2.5f,32f,-11f)
        val feedback = camera.reanchor(306f,363f)
        val returned = feedback.reanchor(363f,105f).reanchor(105f,306f)
        assertEquals(camera,returned)
        assertEquals(306f+camera.dy+80f*camera.scale,363f+feedback.dy+80f*feedback.scale,.001f)
    }

    @Test fun zoomKeepsPointUnderFingersEvenAtLimits() {
        var camera = Camera()
        for (factor in listOf(2f, 100f, .001f, 1f)) {
            camera = camera.gesture(camera.dx + 20 * camera.scale, camera.dy + 80 * camera.scale, 42f, 51f, factor)
            assertTrue(camera.scale in .25f..5f)
            assertEquals(42f, camera.dx + 20 * camera.scale, .001f)
            assertEquals(51f, camera.dy + 80 * camera.scale, .001f)
        }
    }
}

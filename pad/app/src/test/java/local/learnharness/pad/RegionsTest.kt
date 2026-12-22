package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class RegionsTest {
    @Test fun nearbyLabelsUseDifferentEdgesAtCurrentZoom() {
        val a = Region.from(listOf(Dot(0f,0f),Dot(80f,60f)),1f)!!
        val b = Region.from(listOf(Dot(10f,0f),Dot(90f,90f)),1f)!!
        val labels = labelPositions(listOf(a,b),1f)
        assertEquals(Dot(0f,0f),labels[0])
        assertTrue(labels[1] in b.outline && labels[0].distance(labels[1]) >= 26f)
        assertEquals(Dot(10f,0f),labelPositions(listOf(a,b),3f)[1])
    }

    @Test fun diagonalDragInEitherDirectionCreatesTheSameBox() {
        val points = listOf(Dot(10f,-20f),Dot(40f,0f),Dot(70f,20f))
        val box = Region.from(points,1f)!!
        assertEquals(box,Region.from(points.reversed(),1f))
        assertEquals(4,box.outline.size)
        assertEquals(Area(10f,-20f,70f,20f),box.box)
        assertTrue(box.detail.left < box.box.left && box.detail.bottom > box.box.bottom)
    }

    @Test fun freehandOutlineSurvivesNewPenInputAndZoom() {
        val trail = mutableListOf(Dot(5f,0f),Dot(20f,5f),Dot(10f,15f),Dot(0f,10f),Dot(4f,1f))
        val circle = Region.from(trail,1f)!!
        assertEquals(trail,circle.outline)
        assertEquals(circle,Region.from(trail,4f))
        trail.clear()
        assertEquals(5,circle.outline.size)
    }

    @Test fun rejectAccidentalTapOrThinLineInScreenSpace() {
        assertNull(Region.from(listOf(Dot(0f,0f)),2f))
        assertNull(Region.from(listOf(Dot(0f,0f),Dot(100f,1f)),1f))
        val tiny = listOf(Dot(0f,0f),Dot(8f,8f))
        assertNull(Region.from(tiny,1f))
        assertNotNull(Region.from(tiny,2f))
    }

    @Test fun overviewIncludesWholeFigureAndSeparateNoteButNotRemoteInk() {
        val a = Region.from(listOf(Dot(20f,20f),Dot(40f,40f)),1f)!!
        val b = Region.from(listOf(Dot(-180f,40f),Dot(-120f,70f)),1f)!!
        val diagram = Area(0f,0f,480f,360f)
        val nearby = Area(-220f,30f,-170f,60f)
        val far = Area(5000f,0f,5200f,80f)
        val box = overviewBox(listOf(a,b),diagram,listOf(nearby,far))
        assertTrue(box.left < nearby.left && box.right > diagram.right && box.bottom > diagram.bottom)
        assertFalse(box.overlaps(far))
        assertFalse(overviewBox(listOf(b),diagram,listOf(nearby)).overlaps(diagram))
        assertTrue(overviewBox(listOf(a),diagram,emptyList()).right > diagram.right)
    }
}

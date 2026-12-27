package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class RemoteStudyTest {
    @Test fun aPendingCommandCannotBeOverwrittenOrDeliveredTwice() {
        val out=StudyOutbox<String>()
        out.enqueue("station-step-1","start")
        assertThrows(IllegalStateException::class.java) { out.enqueue("station-step-1","duplicate") }
        assertEquals("start",out.take("station-step-1"))
        assertNull(out.take("station-step-1"))
    }

    @Test fun aChangedHostRevisionOrDisconnectDropsTheBody() {
        val out=StudyOutbox<String>()
        out.enqueue("revision-1","open")
        assertNull(out.take("revision-2"))
        assertNull(out.take("revision-1"))
        out.enqueue("revision-2","send")
        out.reset()
        assertNull(out.take("revision-2"))
    }

    @Test fun pairingDisplayIsTheSameSixHexDigitsAsTheDesktop() {
        assertEquals("BA7816",courseCode("abc"))
        assertEquals("E3B0C4",courseCode(""))
    }

    @Test fun aHistoryThumbnailFitsFarAwayInkWithoutMovingItsOriginalPage() {
        val fit=reviewCamera(400f,190f,12500f,-700f,15000f,3100f)
        assertTrue(fit.scale<.25f)
        assertTrue(12500f*fit.scale+fit.dx>=15f)
        assertTrue(15000f*fit.scale+fit.dx<=385f)
        assertEquals(16f,-700f*fit.scale+fit.dy,.01f)
        assertEquals(174f,3100f*fit.scale+fit.dy,.01f)
        assertEquals(1.5f,reviewCamera(400f,190f,5f,7f,5f,7f).scale,0f)
    }
    @Test fun aShortFeedbackPanelCannotCoverTheFirstVisibleLine() {
        val c=Camera(2f,5f,-10f)
        val adjusted=c.fitReader(100f,205f,true,45f)
        assertEquals(12f,adjusted.dy+45f*adjusted.scale,.001f)
        assertEquals(c.reanchor(100f,120f),c.fitReader(100f,120f,true,45f))
        assertEquals(c,c.fitReader(100f,205f,true,4f))
    }
    @Test fun comingBackFromAProvisionalLayoutDoesNotAccumulateAnOffset() {
        val c=Camera(1.1f,5f,96f)
        val ref=PaperAnchor(c,520f)
        for(t in listOf(115f,266f,405f,615f,558f,520f))ref.at(t,0f)
        assertEquals(c,ref.at(520f,0f))
        assertEquals(c.reanchor(520f,558f),ref.at(558f,0f))
    }
    @Test fun reopeningANoteWithExpandedFollowupsKeepsItsFirstLineBelowTheText() {
        val saved=Camera(1f,0f,20f)
        val note=PaperAnchor(saved,144f)
        repeat(4) {
            val short=note.at(205f,33f)
            assertEquals(12f,33f+short.dy,.001f)
            assertEquals(saved,note.at(334f,33f))
            assertEquals(saved,note.at(144f,33f))
        }
    }
    @Test fun historyTitleDisplaysDerivativesWithoutEditingTheTex() {
        assertEquals("求 f′(0)",noteLabel("求 \$f\\prime(0)\$"))
    }
    @Test fun aSavedChoiceOnlyFitsTheSameGrantPromptAndOccurrence() {
        val base=Pick.page("g","id","A 6 B 12","fig")
        assertNotEquals(base,Pick.page("g","id","A 12 B 6","fig"))
        assertNotEquals(base,Pick.page("g","next","A 6 B 12","fig"))
        assertNotEquals(base,Pick.page("grant2","id","A 6 B 12","fig"))
        assertNotEquals(base,Pick.page("g","id","A 6 B 12","newFigure"))
        val c=Choices("0",3,false,emptySet(),false)
        assertNull(Pick.read("A、B|50",c))
        assertNull(Pick.read("C|73",c))
        assertNull(Pick.read("D|90",c))
        val single=Pick(setOf(2),90)
        assertEquals(single,Pick.read(single.pack(),c))
    }
    @Test fun explicitRestoreWaitsForTheHostBetweenTapsAndNeverSubmits() {
        val a=Choices("a",4,true,emptySet(),false)
        val b=a.copy(token="b")
        val c=b.copy(token="c",selected=setOf(0))
        val d=b.copy(token="d",selected=setOf(0,3))
        val flow=PickRestore(Pick(setOf(0,3),70),a,50)
        assertEquals(PickRestore.Step(confidence=70),flow.next(a,50,10))
        assertNull(flow.next(a,50,14))
        assertEquals(PickRestore.Step(index=0),flow.next(b,70,15))
        assertEquals(PickRestore.Step(index=3),flow.next(c,70,16))
        assertNull(flow.next(d,70,17))
        assertTrue(flow.done)
    }
    @Test fun restoreStopsOnCompetingSelectionOrLostAcknowledgement() {
        val a=Choices("a",4,true,emptySet(),false)
        for (changed in listOf(a.copy(token="b",selected=setOf(1)),a)) {
            val flow=PickRestore(Pick(setOf(0,2),null),a,null)
            assertEquals(0,flow.next(a,null,0)?.index)
            assertNull(flow.next(changed,null,if(changed===a)5000 else 40))
            assertTrue(flow.done)
        }
    }
}

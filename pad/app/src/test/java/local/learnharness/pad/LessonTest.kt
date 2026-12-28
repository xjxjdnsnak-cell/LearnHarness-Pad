package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class LessonTest {
    private val lesson=Lesson()
    private val summary=LessonDemo("a","移动视线")
    private val loaded=summary.copy(html="<input type=range>")

    @Test fun localInteractionSurvivesRepeatedLabelsButNotChangingOwnersOrDocuments() {
        lesson.receive("one",summary,null)
        assertFalse(lesson.viewing)
        lesson.show()
        lesson.receive("one",loaded,null)
        lesson.receive("one",summary,null)
        assertTrue(lesson.viewing)
        assertEquals(loaded,lesson.demo)
        lesson.hide()
        assertFalse(lesson.viewing)
        lesson.show()
        lesson.receive("two",summary,null)
        assertFalse(lesson.viewing)
        assertNull(lesson.demo?.html)
        lesson.show()
        lesson.receive("two",summary.copy(id="b"),null)
        assertFalse(lesson.viewing)
        lesson.clear()
        assertNull(lesson.demo)
    }

    @Test fun aTransientOutageKeepsAnOpenLocalDemoButDiscardsAnyReveal() {
        lesson.receive("one",loaded,"ticket")
        lesson.show()
        lesson.requestCheck()
        lesson.disconnected()
        assertTrue(lesson.viewing)
        assertTrue(lesson.offline)
        assertNull(lesson.receive("one",summary,"ticket"))
        assertEquals(loaded,lesson.demo)
        assertFalse(lesson.offline)
        lesson.disconnected()
        lesson.hide()
        assertNull(lesson.demo)
    }

    @Test fun revealIsOnlyOnRequestAndConsumesOneCurrentTicket() {
        assertNull(lesson.receive("one",null,"a",0))
        lesson.requestCheck(0)
        assertEquals("a",lesson.receive("one",null,"a",100))
        assertNull(lesson.receive("one",null,"a",200))
        lesson.requestCheck(300)
        assertNull(lesson.receive("one",null,"a",400))
        assertNull(lesson.receive("one",null,"b",500))
        lesson.requestCheck(600)
        assertNull(lesson.receive("one",null,"c",700))
        lesson.requestCheck(800)
        assertNull(lesson.receive("one",null,"c",5_000_000_000L))
        assertFalse(lesson.opening)
        lesson.requestCheck()
        assertNull(lesson.receive("two",null,"c"))
        assertFalse(lesson.opening)
    }

    @Test fun documentUsesOnlyAnEscapedScriptSandboxAndNoNetworkSources() {
        val raw="""<script>test('a&"b')</script></iframe><iframe src="bad">"""
        val wrap=demoDocument(raw)
        assertEquals(1,Regex("<iframe").findAll(wrap).count())
        assertFalse(wrap.contains(raw))
        assertEquals(1,Regex("<script>").findAll(wrap).count())
        assertTrue(wrap.contains("&amp;&quot;"))
        assertTrue(wrap.contains("sandbox=\"allow-scripts\""))
        assertFalse(wrap.contains("allow-same-origin"))
        assertTrue(wrap.contains("connect-src 'none'"))
        assertTrue(wrap.contains("form-action 'none'"))
    }
}

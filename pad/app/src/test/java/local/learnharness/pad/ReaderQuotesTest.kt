package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class ReaderQuotesTest {
    private val first=Feedback("a","1","old","streaming",null)

    @Test fun interleavedCropsUseGlobalNumbersAndOneLimit() {
        val q=ReaderQuotes()
        fun ink(n: Float) = q.addRegion(Region.from(listOf(Dot(n,0f),Dot(n+20f,20f)),1f)!!)
        q.finish(q.begin(first),"prompt","x")
        ink(0f)
        q.chat.input="原问题"
        q.finish(q.begin(first),"feedback","y")
        ink(10f)
        assertEquals("原问题",q.chat.input)
        assertTrue(q.mixed)
        assertEquals(listOf(2,4),q.inkNumbers)
        q.remove(0)
        assertEquals(listOf(1,3),q.inkNumbers)
        q.remove(1)
        assertFalse(q.frozen)
        assertFalse(q.mixed)
        for (i in 1..7) q.finish(q.begin(first),"prompt","p$i")
        assertEquals(8,q.items.size)
        assertEquals(listOf(1,2),q.inkNumbers)
        q.clear()
        assertTrue(q.inkNumbers.isEmpty())
        assertEquals("",q.chat.input)
    }

    @Test fun freezeOneVisibleRevisionUntilLastRemoval() {
        val quotes=ReaderQuotes()
        quotes.finish(quotes.begin(first),"prompt","first")
        quotes.finish(quotes.begin(first.copy(text="new")),"feedback","second")
        assertEquals(first,quotes.snapshot)
        assertEquals(listOf("prompt","feedback"),quotes.items.map { it.from })
        quotes.remove(0)
        assertTrue(quotes.frozen)
        quotes.remove(0)
        assertFalse(quotes.frozen)
        assertNull(quotes.snapshot)
    }

    @Test fun delayedSelectionCannotCrossPageOrReplaceNewerInput() {
        val quotes=ReaderQuotes()
        val old=quotes.begin(first)
        quotes.clear()
        val newer=quotes.begin(null)
        quotes.finish(old,"feedback","wrong question")
        quotes.finish(newer,"prompt","new question")
        assertEquals("new question",quotes.items.single().text)
        assertNull(quotes.snapshot)
    }

    @Test fun rejectEmptyDuplicateOversizeAndNinthSelection() {
        val quotes=ReaderQuotes()
        fun add(text:String)=quotes.finish(quotes.begin(first),"feedback",text)
        add(" ")
        add("a".repeat(3001))
        assertFalse(quotes.frozen)
        add("0")
        for (i in 0..8) add(i.toString())
        assertEquals(8,quotes.items.size)
        assertEquals("7",quotes.items.last().text)
    }
}

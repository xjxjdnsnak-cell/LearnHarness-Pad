package local.learnharness.pad

import org.junit.Assert.assertEquals
import org.junit.Test

class QuestionTrailTest {
    @Test fun onlySamePaperCompletedAncestorsReturn() {
        val a=QuestionPair("a","one","","原问","原答",true,"旧版自由文本")
        val turns=listOf(a, a.copy(id="b",parent="a",complete=false), a.copy(id="other",parent="a"),
            a.copy(id="c",parent="b"), a.copy(id="d",parent="c",page="two"))
        assertEquals(listOf("a","c"),questionTrail("one","c",turns).map { it.id })
        assertEquals(listOf("d"),questionTrail("two","d",turns).map { it.id })
        assertEquals(emptyList<QuestionPair>(),questionTrail("one","d",turns))
    }
    @Test fun preservesRecentWholePairsWithinBudgetEvenWithLoop() {
        val turns=(0..10).map { QuestionPair("$it","one","${(it+10)%11}","为什么","答".repeat(10000),true) }
        assertEquals(listOf("7","8","9","10"),questionTrail("one","10",turns).map {it.id})
        assertEquals(11,questionTrail("one","10",turns.map { it.copy(answer="答") }).size)
    }
}

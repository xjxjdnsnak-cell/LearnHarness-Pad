package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class PaperQuestionTest {
    private val stem="📐 先看定义\nA. 题干中的列表\n再求 \$f'(1)$"
    private val a="〔图 2〕\nB. 选项内的子步骤\n含公式 \$x^2$"
    private val prompt="**第 $2$ 题（共 $3$ 题）**\n\n$stem\nA. $a\nB. 12"
    private val starts=listOf(prompt.indexOf("A. 〔"),prompt.lastIndexOf("B. 12"))

    @Test fun preciseBoundariesPreserveLabelsAndCompactFallback() {
        val paper=PaperQuestion.read(prompt,starts)
        assertEquals("第 2 题",paper.title)
        assertEquals("3",paper.total)
        assertEquals(stem,paper.stem)
        assertEquals(listOf(a,"12"),paper.rows)
        assertEquals("$stem\nA. $a\nB. 12",paper.withOptions)
        assertEquals(stem,PaperQuestion.read("## 第三题\n$stem",emptyList()).stem)
    }

    @Test fun oldMissingOrBrokenBoundariesNeverCreateClickableRows() {
        for (offsets in listOf(emptyList(),starts.reversed(),listOf(-1,starts[1]),
            listOf(starts[0],prompt.length),starts.map { it-1 },listOf(starts[0],starts[0]))) {
            val paper=PaperQuestion.read(prompt,offsets)
            assertTrue(paper.rows.isEmpty())
            assertEquals("$stem\nA. $a\nB. 12",paper.stem)
        }
        assertTrue(PaperQuestion.read("Z\nA. \nB. 2",listOf(2,6)).rows.isEmpty())
        for(text in listOf("第 2 题：计算下式","第 2 题","第 2 题\n\n")) {
            assertEquals(text,PaperQuestion.read(text,emptyList()).stem)
        }
    }

    @Test fun displayedSelectionTracksNativeSingleMultiAndPendingSubmission() {
        val choice=Choices("one",4,false,setOf(1),true)
        fun checked(rows:AnswerRows)=(0 until rows.choice.size).filter(rows::checked)
        val single=AnswerRows(choice,null,true)
        assertEquals(listOf(1),checked(single))
        assertEquals(listOf(2),checked(single.copy(pending=2,enabled=false)))
        val multi=single.copy(choice=choice.copy(multi=true,selected=setOf(1,2)))
        assertEquals(listOf(0,1,2),checked(multi.copy(pending=0)))
        assertEquals(listOf(1),checked(multi.copy(pending=2)))
        assertEquals(listOf(1,2),checked(multi.copy(enabled=false,pending=AnswerControl.SUBMIT)))
        assertEquals(listOf(1,2),checked(multi.copy(enabled=false)))
    }

    @Test fun penTapDoesNotLeaveAnEmptyQuoteOrDropAnExistingOne() {
        val quotes=ReaderQuotes()
        quotes.cancelStroke(quotes.begin(null))
        assertFalse(quotes.frozen)
        assertEquals("",quotes.message)
        val old=quotes.begin(null)
        val current=quotes.begin(null)
        quotes.cancelStroke(old)
        assertTrue(quotes.frozen)
        val item=quotes.finish(current,"prompt","  x + 1  ")!!
        quotes.cancelStroke(quotes.begin(null))
        assertEquals("x + 1",item.text)
        assertEquals(listOf(item),quotes.items.toList())
        assertTrue(quotes.frozen)
        quotes.remove(0)
        assertFalse(quotes.frozen)
    }

    @Test fun keepBadgesOffSmallGlyphsAndAwayFromScreenEdges() {
        val view=Area(0f,0f,320f,240f)
        for(box in listOf(Area(110f,92f,140f,108f),Area(292f,32f,311f,52f),Area(4f,2f,32f,22f))) {
            val p=box.badge(view,16f)
            assertTrue(view.includes(p,-16f))
            assertFalse(box.includes(p,14f))
        }
        val box=Area(68f,30f,104f,60f)
        val p=box.badge(view,16f)
        assertTrue(p.distance(box.badge(view,16f,listOf(p)))>=32f)
    }

    @Test fun firstFitUsesAvailablePaperAndLeavesRoomForDerivation() {
        for ((width,height) in listOf(810f to 620f,848f to 426f)) {
            val camera=figureCamera(width,height,-120f,54f,680f,420f,true)
            val left=camera.dx-120f*camera.scale
            assertTrue(left>=15.99f)
            assertEquals(width/2,left+340f*camera.scale,.01f)
            assertEquals(16f,camera.dy+54f*camera.scale,.01f)
            assertTrue(16f+420f*camera.scale<height*.65f)
            assertTrue(figureCamera(width,height,-120f,54f,680f,420f,false).scale>=camera.scale)
        }
    }

    @Test fun openingTallReaderDoesNotShiftTheWholeDraftOffscreen() {
        val camera=Camera(1.7f,18f,12f)
        assertEquals(camera,camera.fitReader(120f,590f,true))
        assertEquals(camera,camera.fitReader(590f,120f,true))
        assertEquals(camera.reanchor(100f,120f),camera.fitReader(100f,120f,true))
        assertEquals(camera.reanchor(120f,590f),camera.fitReader(120f,590f,false))
    }
}

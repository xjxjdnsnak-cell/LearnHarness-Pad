package local.learnharness.pad

import org.junit.Assert.*
import org.junit.Test

class NotebookTest {
    private val note = Note(title="函数图像",project="one",tags="易错点 Graph")

    @Test fun projectUsesIdentityAcrossRenameAndDeletion() {
        val renamed = Project("one","数学")
        assertEquals(renamed,listOf(Project("two","数学"),renamed).resolve(note.project))
        assertEquals(unfiled,listOf(Project("two","数学")).resolve(note.project))
        assertEquals(unfiled,emptyList<Project>().resolve(""))
    }

    @Test fun searchCombinesTitleTagAndProject() {
        val math=Project("one","数学")
        assertTrue(note.matches("  数学 graph 图像  ",math))
        assertFalse(note.matches("函数 物理",math))
        assertTrue(note.matches("",math))
    }

    @Test fun correctionOwnsADistinctNoteAndKeepsTheSourceIntact() {
        val src=NoteSource(note.uid,"求导","只有计算错了","figure",byteArrayOf(7))
        val original=NoteDraft(note,src,answer="C",turns="这步怎么算？",refs="1,2",origin="q2")
        val copy=original.forCorrection(true,false)
        assertNotEquals(note.uid,copy.note.uid)
        assertEquals(copy.note.uid,copy.source!!.uid)
        assertEquals(src.prompt,copy.source.prompt)
        assertEquals(src.feedback,copy.source.feedback)
        assertArrayEquals(src.image,copy.source.image)
        assertEquals("q2",copy.origin)
        assertEquals("1,2",copy.refs)
        assertTrue(copy.note.body.contains("这步怎么算？"))
        assertEquals("**答案** C",original.forCorrection(false,false).note.body)
        assertEquals("",original.forCorrection(false,false).refs)
        assertEquals(note.uid,src.uid)
        assertEquals("",note.body)
    }

    @Test fun aSavedTitleIdentifiesTheProblemWithoutChangingTheQuestion() {
        val text="**第 \$2\$ 题（共 \$3\$ 题）**\n\n已知 \$f(x)=(2x+1)^2\$，求 \$f'(1)\$。\nA. 10\nB. 12"
        val expected="已知 f(x)=(2x+1)²，求 f'(1)。"
        assertEquals(expected,questionTitle(text))
        assertEquals("求导",questionTitle("### 第三题：求导"))
        assertEquals("已知 g(x)=3x²",questionTitle("第3题(共3题)\n已知\n\$\$g(x)=3x^2\$\$\n求导"))
        assertEquals("第 4 题",questionTitle("第 4 题\nA. 10\nB. 12"))
        assertEquals("求 x 的值",questionTitle("\n求 x 的值\nA. 10"))
        assertEquals("",questionTitle("\n"))
        assertEquals("A".repeat(49),questionTitle("A".repeat(49)+"🔢"))
        val (fresh,src)=practiceCopy(note,NoteSource(note.uid,text,"讲解",null,null))
        assertEquals("重做 · "+expected,fresh.title)
        assertEquals(text,src.prompt)
    }

    @Test fun labelKeepsTheFullFormulaInStorage() {
        val source="**求** \$f(x)=(2x+1)^2\$，\$3\\times 4\$"
        assertEquals("求 f(x)=(2x+1)²，3× 4",noteLabel(source))
        assertEquals("预算 \$3",noteLabel("预算 \$3"))
        assertEquals("x^20",noteLabel("\$x^20\$"))
        val clipped=NoteText(note.uid,"","$"+"x".repeat(27)+"\$ 错在最后一步 \$4\\times3=12\$")
        val excerpt=noteHit(note,Project("one","数学"),clipped,listOf("错在最后"))!!.excerpt
        assertTrue(excerpt.contains("4×3=12"))
        assertFalse(excerpt.contains("$"))
        assertTrue(noteHit(note,Project("one","数学"),NoteText(note.uid,"",source),listOf("times"))!!.excerpt.contains("times"))
    }

    @Test fun findASavedExplanationAndRedoWithoutSpoilers() {
        val math=Project("one","数学")
        val long="A".repeat(160)+"这里漏乘内层导数，因此应当得到 12。"
        val source=NoteText(note.uid,"求 f'(1)",long)
        val query=note.copy(body="草稿记录")
        val hit=noteHit(query,math,source,listOf("数学","graph","草稿","f'","内层导数"))
        assertEquals("反馈",hit?.tab)
        assertTrue(hit!!.description.contains("内层导数"))
        assertTrue(hit.excerpt.length<100)
        assertNull(noteHit(query,math,source,listOf("物理","内层导数")))
        val old=NoteSource(note.uid,source.prompt,long,"figure",byteArrayOf(1,2,3))
        val (copy,clean)=practiceCopy(query,old)
        assertNotEquals(query.uid,copy.uid)
        assertEquals(copy.uid,clean.uid)
        assertEquals(query.project,copy.project)
        assertTrue(copy.body.isBlank() && copy.tags.isBlank() && clean.feedback.isBlank())
        assertEquals(source.prompt,clean.prompt)
        assertArrayEquals(old.image,clean.image)
        assertEquals(long,old.feedback)
        assertEquals(listOf(1f to 2f, 3f to 4f),savedPositions("1,2;3,4;NaN,2;1,2;3;;"))
    }

    @Test fun revisionsSurviveRestoreWithoutReusingAnOldVersion() {
        val trash=note.copy(trash=true).changed()
        val restored=trash.copy(trash=false).changed()
        assertEquals(note.uid,restored.uid)
        assertEquals(3,setOf(note.version,trash.version,restored.version).size)
        assertNotEquals(Note(title=note.title,project=note.project).uid,note.uid)
    }
}

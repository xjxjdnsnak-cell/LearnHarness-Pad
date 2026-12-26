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

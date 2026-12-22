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

    @Test fun revisionsSurviveRestoreWithoutReusingAnOldVersion() {
        val trash=note.copy(trash=true).changed()
        val restored=trash.copy(trash=false).changed()
        assertEquals(note.uid,restored.uid)
        assertEquals(3,setOf(note.version,trash.version,restored.version).size)
        assertNotEquals(Note(title=note.title,project=note.project).uid,note.uid)
    }
}

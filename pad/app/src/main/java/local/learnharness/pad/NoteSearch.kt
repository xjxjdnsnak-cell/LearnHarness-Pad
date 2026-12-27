package local.learnharness.pad

import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// Read just the immutable text when the library is searched. No ink or image
// bytes are loaded to find a formula or a sentence in yesterday's explanation.
internal data class NoteText(val uid:String,val prompt:String,val feedback:String)
internal data class NoteHit(val field:String,val excerpt:String) {
    val description get()="$field · $excerpt"
    val tab get()=when(field) { "讲解" -> "反馈"; "正文","题干" -> field; else -> "" }
}

private val spaces=Regex("\\s+")
// Single-line labels use plain glyphs. The note, search index and full math
// rendering keep the original Markdown and TeX, including user-supplied titles.
private val inlineMath=Regex("""\$\$?([^$\n]+?)\$\$?""")
private val strongText=Regex("""\*\*([^*\n]+?)\*\*""")
private val smallPower=Regex("""\^([23])(?![0-9])""")
private val operators=Regex("""\\(times|cdot|leq|geq|neq|pi|theta|alpha|beta|infty|prime)(?![A-Za-z])""")
private val symbols=mapOf("times" to "×","cdot" to "·","leq" to "≤","geq" to "≥","neq" to "≠",
    "pi" to "π","theta" to "θ","alpha" to "α","beta" to "β","infty" to "∞","prime" to "′")
internal fun noteLabel(text:String):String {
    val plain=strongText.replace(text) { it.groupValues[1] }
    return inlineMath.replace(plain) { match ->
        operators.replace(match.groupValues[1]) { symbols.getValue(it.groupValues[1]) }
            .replace(smallPower) { if(it.groupValues[1]=="2")"²" else "³" }
    }
}
// Ignore the progress indicator that the desktop puts above a quiz. Keep the
// source, user-edited titles and the text after the heading completely separate.
private val quizNumber=Regex("""^(?:第\s*[0-9零〇一二三四五六七八九十百]+\s*题|(?:题目|问题|例题)\s*\d+)(?:\s*[（(]\s*共\s*\d+\s*题\s*[）)])?\s*[、:：.]?\s*""")
private val optionStart=Regex("""^[A-H](?:[.、．:：)）]|\s+\|)""")
private val intro=Regex("""^(?:已知|设|若|给定|求|计算|题目|题干|单选题|多选题)\s*[:：]?$""")
internal fun questionTitle(prompt:String):String {
    val lines=noteLabel(prompt).lineSequence().map { it.trim().trimStart('#').trim() }
        .filter(String::isNotBlank)
    val title=StringBuilder()
    for(raw in lines) {
        val text=quizNumber.replaceFirst(raw,"").trim()
        if(text.isEmpty())continue
        if(optionStart.containsMatchIn(text))break
        if(title.isNotEmpty())title.append(' ')
        title.append(text)
        if(!intro.matches(text) && !text.endsWith('：') && !text.endsWith(':'))break
    }
    return title.toString().ifBlank { lines.firstOrNull().orEmpty() }
        .replace(spaces," ").take(50).trimEnd().dropLastWhile { it.isHighSurrogate() }
}

internal fun noteHit(note:Note,project:Project,source:NoteText?,terms:List<String>):NoteHit? {
    val fields=listOf("标题" to note.title,"标签" to note.tags,"项目" to project.name,
        "正文" to note.body,"题干" to source?.prompt.orEmpty(),"讲解" to source?.feedback.orEmpty())
    if(terms.isEmpty())return null
    var hit:NoteHit?=null
    var score=-1
    for(term in terms) {
        val (name,raw)=fields.firstOrNull { it.second.contains(term,true) } ?: return null
        // Prefer the most specific text match over a filter such as the course name.
        val weight=if(name=="正文" || name=="题干" || name=="讲解")term.length else 0
        if(weight>score) {
            score=weight
            // Normalize the complete field before clipping, keeping literal TeX searches intact.
            val text=noteLabel(raw).takeIf { it.contains(term,true) } ?: raw
            val i=text.indexOf(term,ignoreCase=true)
            val start=maxOf(0,i-26)
            val end=minOf(text.length,i+term.length+54)
            val slice=text.substring(start,end).replace(spaces," ").trim()
            hit=NoteHit(name,(if(start>0)"…" else "")+slice+(if(end<text.length)"…" else ""))
        }
    }
    return hit
}

@Composable internal fun searchNotes(book:Notebook,query:String,trash:Boolean):Map<String,NoteHit> {
    val q=query.trim()
    if(q.isEmpty())return emptyMap()
    val items=book.items
    val projects=book.projects
    val results by produceState<Map<String,NoteHit>>(emptyMap(),items,projects,q,trash) {
        value=emptyMap()
        delay(90)
        value=withContext(Dispatchers.IO) {
            val terms=q.split(spaces)
            val sources=book.searchText(trash).associateBy { it.uid }
            items.asSequence().filter { it.trash==trash }.mapNotNull { n->
                noteHit(n,projects.resolve(n.project),sources[n.uid],terms)?.let { n.uid to it }
            }.toMap()
        }
    }
    return results
}

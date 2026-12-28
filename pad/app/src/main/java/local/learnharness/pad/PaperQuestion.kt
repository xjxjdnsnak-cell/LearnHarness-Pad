package local.learnharness.pad

/** Display-only projection. The unmodified prompt still owns notes, quotes and submission. */
internal data class PaperQuestion(
    val number:String="", val total:String="", val stem:String="", val rows:List<String> = emptyList()
) {
    val title get()=if(number.isBlank()) "本题" else "第 $number 题"

    // Old clients and narrow panes still use the compact native answer bar.
    val withOptions by lazy {
        if(rows.isEmpty())stem else buildString {
            append(stem)
            for ((i,label) in rows.withIndex()) append("\n").append('A'+i).append(". ").append(label)
        }
    }

    companion object {
        private val heading=Regex("""第\s*([0-9零〇一二三四五六七八九十百]+)\s*题(?:\s*[（(]\s*共\s*(\d+)\s*题\s*[）)])?[.。:：]?""")

        fun read(prompt:String,starts:List<Int>):PaperQuestion {
            // Never turn a list that happens to start with A./B. into answer controls.
            val valid=starts.size in 1..26 && starts.indices.all { i ->
                val at=starts[i]
                at in 0 until prompt.length && (i==0 || at>starts[i-1]+3) &&
                    (at==0 || prompt[at-1]=='\n') && prompt.startsWith(('A'+i)+". ",at)
            }
            val labels=if(!valid) emptyList() else starts.mapIndexed { i,at ->
                prompt.substring(at+3,starts.getOrNull(i+1)?.minus(1) ?: prompt.length)
            }.takeIf { list -> list.none { it.isBlank() } }.orEmpty()
            val body=if(labels.isEmpty())prompt else prompt.take(starts.first()).trimEnd()
            val text=body.trimStart('\r','\n')
            val line=noteLabel(text.substringBefore('\n')).trim().trimStart('#').trim()
            val header=heading.matchEntire(line)
            val rest=text.substringAfter('\n',"").trimStart('\n','\r')
            if(header==null || rest.isBlank())return PaperQuestion(stem=body,rows=labels)
            return PaperQuestion(header.groupValues[1],header.groupValues[2],rest,labels)
        }
    }
}

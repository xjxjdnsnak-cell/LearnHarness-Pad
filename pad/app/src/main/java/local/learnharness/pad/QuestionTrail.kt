package local.learnharness.pad

/** Only follow explicit parent ids from this paper. Old free-form context stays opaque. */
internal data class QuestionPair(
    val id:String, val page:String, val parent:String, val question:String, val answer:String,
    val complete:Boolean, val legacy:String=""
)
internal fun questionTrail(page:String, id:String, entries:List<QuestionPair>):List<QuestionPair> {
    val byId=entries.associateBy { it.id }
    val out=mutableListOf<QuestionPair>()
    val visited=mutableSetOf<String>()
    var remaining=46000
    var next=id
    while(next.isNotBlank() && visited.add(next)) {
        val turn=byId[next] ?: break
        if(turn.page!=page) break
        if(turn.complete && turn.question.isNotBlank() && turn.answer.isNotBlank()) {
            remaining-=turn.question.length+turn.answer.length+32
            if(remaining<0) break
            out.add(turn)
        }
        next=turn.parent
    }
    return out.asReversed()
}

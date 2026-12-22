package local.learnharness.pad

enum class StepRole(val label: String) {
    FINAL("最终解法"), DRAFT("草稿"), DISCARDED("作废")
}

// Keep ids and paint order stable. Undo swaps the two maps, just like a move.
fun <T> markSteps(items: Map<Long,T>, role: StepRole, get: (T)->StepRole, set: (T,StepRole)->T): Edit<T>? {
    val old = items.filterValues { get(it) != role }
    if (old.isEmpty()) return null
    return Edit(old.mapValues { set(it.value,role) },old)
}

data class RoleCounts(val draft: Int=0, val final: Int=0, val discarded: Int=0) {
    fun <T> change(edit: Edit<T>, get: (T)->StepRole): RoleCounts {
        var d=draft
        var f=final
        var x=discarded
        fun update(line: T, n: Int) {
            when (get(line)) {
                StepRole.DRAFT -> d+=n
                StepRole.FINAL -> f+=n
                StepRole.DISCARDED -> x+=n
            }
        }
        edit.removed.values.forEach { update(it,-1) }
        edit.added.values.forEach { update(it,1) }
        return RoleCounts(d,f,x)
    }
}

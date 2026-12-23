package io.github.bartlomiejkrawczyk.linearsolver.model

/**
 * Finds a minimal part of [items] that is still infeasible, given that all of them together are (QuickXplain).
 *
 * It halves the items repeatedly, so a small conflict among many items needs few calls of [infeasible]. If that
 * function is unsure, it must return false: the result is then still infeasible, but may not be minimal.
 */
internal fun <T> findConflict(items: List<T>, infeasible: (List<T>) -> Boolean): List<T> {
    // Returns the part of candidates that is needed for a conflict, in addition to required.
    fun search(required: List<T>, isNew: Boolean, candidates: List<T>): List<T> {
        if (isNew && infeasible(required)) return emptyList()
        if (candidates.size <= 1) return candidates
        val middle = candidates.size / 2
        val first = candidates.subList(0, middle)
        val second = candidates.subList(middle, candidates.size)
        val fromSecond = search(required + first, isNew = true, second)
        val fromFirst = search(required + fromSecond, isNew = fromSecond.isNotEmpty(), first)
        return fromFirst + fromSecond
    }
    return search(emptyList(), isNew = false, items)
}

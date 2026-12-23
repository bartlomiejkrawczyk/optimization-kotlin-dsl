package io.github.bartlomiejkrawczyk.linearsolver.cp

import io.github.bartlomiejkrawczyk.linearsolver.OptimizerDslMarker
import io.github.bartlomiejkrawczyk.linearsolver.expression.Expression

/**
 * A possible step from one node to another, taken when [used] is true.
 *
 * An arc from a node to itself means that the node is skipped.
 */
public data class CpArc<out T>(
    public val from: T,
    public val to: T,
    public val used: CpLiteral,
)

/**
 * Changes the level of a reservoir by [change] at [time].
 *
 * @property active Whether the event takes place. Always, if `null`.
 */
public data class CpEvent(
    public val time: Expression,
    public val change: Int,
    public val active: CpLiteral? = null,
)

/** Collects the transitions of an automaton. */
@OptimizerDslMarker
public class CpAutomatonBuilder internal constructor() {

    internal val transitions: MutableMap<Pair<Int, Long>, Int> = linkedMapOf()

    /** Allows moving from state [from] to state [to] when the next value is [value]. */
    public fun transition(from: Int, value: Number, to: Int) {
        val previous = transitions.put(from to wholeNumber(value), to)
        require(previous == null || previous == to) { "State $from has two transitions for value $value: to $previous and $to" }
    }
}

package io.github.bartlomiejkrawczyk.linearsolver.objective

import io.github.bartlomiejkrawczyk.linearsolver.OptimizerDslMarker
import io.github.bartlomiejkrawczyk.linearsolver.expression.Polynomial
import io.github.bartlomiejkrawczyk.linearsolver.model.OptimizerExtensions
import io.github.bartlomiejkrawczyk.linearsolver.utils.OptimizerStringUtils.formatDouble

/** One of several goals that are optimized in order. Later goals may worsen it by at most [allowedLoss]. */
internal class RankedGoal<out E : Polynomial>(val goal: Goal, val expression: E, val allowedLoss: Double) {

    override fun toString(): String = buildString {
        append("${goal.name.lowercase()}: $expression")
        if (allowedLoss > 0) append(" (allowed loss ${formatDouble(allowedLoss)})")
    }
}

internal fun requireAllowedLoss(allowedLoss: Number): Double {
    val value = allowedLoss.toDouble()
    require(value >= 0 && value.isFinite()) { "Allowed loss must be a number of at least 0, but was $allowedLoss" }
    return value
}

/** Receiver of `rankedGoals` in the linear DSL. Lists goals from the most to the least important. */
@OptimizerDslMarker
public class RankedGoalsBuilder internal constructor() : OptimizerExtensions {

    internal val goals = mutableListOf<RankedGoal<Polynomial>>()

    /** Minimizes [expression]. Later goals may make it larger by at most [allowedLoss]. */
    public fun min(expression: Polynomial, allowedLoss: Number = 0) {
        goals += RankedGoal(Goal.MIN, expression, requireAllowedLoss(allowedLoss))
    }

    /** Maximizes [expression]. Later goals may make it smaller by at most [allowedLoss]. */
    public fun max(expression: Polynomial, allowedLoss: Number = 0) {
        goals += RankedGoal(Goal.MAX, expression, requireAllowedLoss(allowedLoss))
    }
}

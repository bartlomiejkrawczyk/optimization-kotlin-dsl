package io.github.bartlomiejkrawczyk.linearsolver.cp

import io.github.bartlomiejkrawczyk.linearsolver.OptimizerDslMarker
import io.github.bartlomiejkrawczyk.linearsolver.expression.Expression
import io.github.bartlomiejkrawczyk.linearsolver.model.OptimizerExtensions
import io.github.bartlomiejkrawczyk.linearsolver.objective.Goal
import io.github.bartlomiejkrawczyk.linearsolver.objective.RankedGoal
import io.github.bartlomiejkrawczyk.linearsolver.objective.requireAllowedLoss

/** Receiver of [CpModelBuilder.rankedGoals]. Lists goals from the most to the least important. */
@OptimizerDslMarker
public class CpRankedGoalsBuilder internal constructor() : OptimizerExtensions {

    internal val goals = mutableListOf<RankedGoal<Expression>>()

    /** Minimizes [expression]. Later goals may make it larger by at most [allowedLoss], a whole number. */
    public fun min(expression: Expression, allowedLoss: Number = 0) {
        add(Goal.MIN, expression, allowedLoss)
    }

    /** Maximizes [expression]. Later goals may make it smaller by at most [allowedLoss], a whole number. */
    public fun max(expression: Expression, allowedLoss: Number = 0) {
        add(Goal.MAX, expression, allowedLoss)
    }

    private fun add(goal: Goal, expression: Expression, allowedLoss: Number) {
        val loss = requireAllowedLoss(wholeNumber(allowedLoss))
        goals += RankedGoal(goal, requireFinite(expression), loss)
    }
}

internal fun requireFinite(expression: Expression): Expression {
    require((expression.coefficients.values + expression.constant).all { it.isFinite() }) {
        "Objective must contain only finite numbers: $expression"
    }
    return expression
}

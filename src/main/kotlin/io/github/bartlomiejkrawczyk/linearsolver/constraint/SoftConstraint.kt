package io.github.bartlomiejkrawczyk.linearsolver.constraint

import io.github.bartlomiejkrawczyk.linearsolver.expression.BooleanLiteral
import io.github.bartlomiejkrawczyk.linearsolver.utils.OptimizerStringUtils.formatDouble

/** A constraint that may be violated at a cost. Created by `softly` in the linear DSL. */
public class SoftConstraint internal constructor(
    /** The constraint that should hold. */
    public val constraint: Constraint,
    /** Cost of each unit of violation. */
    public val penalty: Double,
) {
    internal var result: Double? = null

    /**
     * By how much the constraint is violated in the latest solution, or 0 if it holds.
     *
     * Throws if the model is unsolved or has no solution.
     */
    public val violation: Double
        get() = result ?: throw IllegalStateException("'$constraint' has no violation: the model is unsolved or has no solution")

    /** Applies this constraint only when [condition] is true. See [Constraint.onlyIf]. */
    public infix fun onlyIf(condition: BooleanLiteral): SoftConstraint = apply { constraint onlyIf condition }

    override fun toString(): String = "$constraint (penalty ${formatDouble(penalty)} per unit)"
}

internal fun requirePenalty(penalty: Number): Double {
    val value = penalty.toDouble()
    require(value > 0 && value.isFinite()) { "Penalty must be a positive number, but was $penalty" }
    return value
}

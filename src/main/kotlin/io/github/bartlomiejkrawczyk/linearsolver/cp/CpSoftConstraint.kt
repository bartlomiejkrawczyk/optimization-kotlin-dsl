package io.github.bartlomiejkrawczyk.linearsolver.cp

import io.github.bartlomiejkrawczyk.linearsolver.utils.OptimizerStringUtils.formatDouble

/** A constraint that may be violated at a cost. Created by [CpModelBuilder.softly]. */
public class CpSoftConstraint internal constructor(
    internal val relaxed: CpConstraint,
    /** Cost of each unit of violation. */
    public val penalty: Double,
    internal val violations: List<CpIntVar>,
) {
    /**
     * By how much the constraint is violated in the latest solution, or 0 if it holds.
     *
     * Throws if the model is unsolved or has no solution.
     */
    public val violation: Long
        get() = violations.sumOf { it.solutionValue }

    /** Applies this constraint only when [condition] is true. */
    public infix fun onlyIf(condition: CpLiteral): CpSoftConstraint = apply { relaxed onlyIf condition }

    override fun toString(): String = "$relaxed (penalty ${formatDouble(penalty)} per unit)"
}

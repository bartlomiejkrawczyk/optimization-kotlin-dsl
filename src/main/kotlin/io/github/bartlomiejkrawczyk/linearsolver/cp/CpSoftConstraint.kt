package io.github.bartlomiejkrawczyk.linearsolver.cp

import io.github.bartlomiejkrawczyk.linearsolver.expression.Expression
import io.github.bartlomiejkrawczyk.linearsolver.expression.VariableName
import io.github.bartlomiejkrawczyk.linearsolver.utils.OptimizerStringUtils.formatDouble

/** A constraint that may be violated at a cost. Created by [CpModelBuilder.softly]. */
public class CpSoftConstraint internal constructor(
    internal val relaxed: CpConstraint,
    /** Cost of each unit of violation. */
    public val penalty: Double,
    private val above: CpIntVar?,
    private val below: CpIntVar?,
    private val limits: CpLimits,
) {
    internal val violations: List<CpIntVar> = listOfNotNull(above, below)

    /** Lowers the violation to what [values] need. The search leaves it higher when the current goal ignores it. */
    internal fun tighten(values: MutableMap<VariableName, Long>) {
        val applies = relaxed.conditions.all { condition ->
            when (condition) {
                is CpBoolVar -> values.getValue(condition.name) == 1L
                is CpNegation -> values.getValue(condition.variable.name) == 0L
            }
        }
        val value = limits.expression.wholeValue(values)
        above?.let { values[it.name] = if (applies) maxOf(0, value - limits.range.last) else 0 }
        below?.let { values[it.name] = if (applies) maxOf(0, limits.range.first - value) else 0 }
    }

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

/** Evaluates an expression with whole coefficients without rounding. */
internal fun Expression.wholeValue(values: Map<VariableName, Long>): Long =
    coefficients.entries.fold(constant.toLong()) { sum, (name, coefficient) ->
        Math.addExact(sum, Math.multiplyExact(coefficient.toLong(), values.getValue(name)))
    }

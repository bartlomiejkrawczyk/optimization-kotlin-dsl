package io.github.bartlomiejkrawczyk.linearsolver.constraint

import com.google.ortools.linearsolver.MPConstraint
import com.google.ortools.linearsolver.MPSolver
import io.github.bartlomiejkrawczyk.linearsolver.expression.Polynomial
import io.github.bartlomiejkrawczyk.linearsolver.utils.OptimizerStringUtils.formatDouble

/**
 * Represents a linear or quadratic constraint in the optimization model.
 *
 * Example:
 * ```kotlin
 * val c = Constraint(
 *     name = "capacity",
 *     left = x1 + 2*x2,
 *     right = 10,
 *     relationship = Relationship.LESS_EQUALS
 * )
 * // -> x1 + 2*x2 <= 10
 * ```
 *
 * @property name Optional name of the constraint.
 * @property left Left-hand side expression.
 * @property right Right-hand side expression, or the lower bound of a [Relationship.WITHIN] constraint.
 * @property relationship Type of relation.
 * @property upperBound Upper bound of a [Relationship.WITHIN] constraint, otherwise `null`.
 */
public data class Constraint(
    val name: String? = null,
    val left: Polynomial,
    val right: Polynomial,
    val relationship: Relationship,
    var constraint: MPConstraint? = null,
    val upperBound: Double? = null,
) {
    /** Integer solvers have no dual values, but OR-Tools would return a meaningless number. */
    internal var hasDualValues: Boolean = true

    private fun continuousConstraint(): MPConstraint {
        check(hasDualValues) { "Dual values are only available for linear constraints on a continuous solver, such as GLOP" }
        return constraint ?: throw IllegalStateException("The model is unsolved or has no solution")
    }

    /**
     * Advanced usage: returns the dual value of the constraint in the current
     * solution. Throws without a solution or on integer solvers.
     */
    public val dualValue: Double
        get() =
            continuousConstraint()
                .dualValue()

    /**
     * Advanced usage: returns the basis status of the constraint.
     *
     * Throws without a solution or on integer solvers.
     *
     * Note that if a constraint `linear_expression in [lb, ub]` is transformed
     * into `linear_expression + slack = 0` with slack in `[-ub, -lb]`, then this
     * status is the same as the status of the slack variable with `AT_UPPER_BOUND`
     * and `AT_LOWER_BOUND` swapped.
     *
     * @see MPSolver#BasisStatus.
     */
    public val basisStatus: MPSolver.BasisStatus
        get() =
            continuousConstraint()
                .basisStatus()

    override fun toString(): String {
        return buildString {
            if (name != null) {
                append("$name: ")
            }

            if (relationship == Relationship.WITHIN) {
                append("$right <= $left <= ${formatDouble(upperBound ?: Double.POSITIVE_INFINITY)}")
                return@buildString
            }

            append("$left ")

            when (relationship) {
                Relationship.LESS_EQUALS -> append("<=")
                Relationship.EQUALS -> append("=")
                Relationship.GREATER_EQUALS -> append(">=")
                Relationship.WITHIN -> {}
            }

            append(" $right")
        }
    }
}

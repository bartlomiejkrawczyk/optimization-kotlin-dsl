package io.github.bartlomiejkrawczyk.linearsolver.constraint

import com.google.ortools.linearsolver.MPConstraint
import com.google.ortools.linearsolver.MPSolver
import io.github.bartlomiejkrawczyk.linearsolver.expression.BooleanLiteral
import io.github.bartlomiejkrawczyk.linearsolver.expression.Polynomial
import io.github.bartlomiejkrawczyk.linearsolver.expression.Variable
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
 * @property conditions The constraint only applies when all of these are true. See [onlyIf].
 */
public data class Constraint(
    val name: String? = null,
    val left: Polynomial,
    val right: Polynomial,
    val relationship: Relationship,
    var constraint: MPConstraint? = null,
    val upperBound: Double? = null,
    var conditions: List<BooleanLiteral> = emptyList(),
) {
    /**
     * Applies this constraint only when [condition] is true. Repeated calls add conditions.
     *
     * Only SCIP, the default solver, supports conditions.
     *
     * Example:
     * ```kotlin
     * shipped le 100 onlyIf open
     * shipped eq 0 onlyIf !open
     * ```
     */
    public infix fun onlyIf(condition: BooleanLiteral): Constraint = apply { conditions = conditions + condition }

    /** Applies this constraint only when all [conditions] are true. */
    public fun onlyIf(vararg conditions: BooleanLiteral): Constraint = apply { this.conditions += conditions }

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
                append("${describe(right)} <= ${describe(left)} <= ${formatDouble(upperBound ?: Double.POSITIVE_INFINITY)}")
                appendConditions()
                return@buildString
            }

            append("${describe(left)} ")

            when (relationship) {
                Relationship.LESS_EQUALS -> append("<=")
                Relationship.EQUALS -> append("=")
                Relationship.GREATER_EQUALS -> append(">=")
                Relationship.WITHIN -> {}
            }

            append(" ${describe(right)}")
            appendConditions()
        }
    }

    /** Leaves out the type that variables show on their own, such as `(int) x`. */
    private fun describe(expression: Polynomial): String =
        if (expression is Variable) expression.name.value else expression.toString()

    private fun StringBuilder.appendConditions() {
        if (conditions.isEmpty()) return
        val names = conditions.map { describe(it) }
        append(" only if ${names.joinToString(" and ")}")
    }
}

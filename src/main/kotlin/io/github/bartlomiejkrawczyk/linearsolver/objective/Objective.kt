package io.github.bartlomiejkrawczyk.linearsolver.objective

import com.google.ortools.linearsolver.MPObjective
import io.github.bartlomiejkrawczyk.linearsolver.expression.Polynomial

/**
 * Represents an objective function for an optimization problem.
 *
 * Example:
 * ```kotlin
 * val objective = Objective(3*x1 + 2*x2, Goal.MAX)
 * // -> maximize 3*x1 + 2*x2
 * ```
 *
 * @property expression The linear or quadratic expression being optimized.
 * @property goal The optimization direction (minimize or maximize).
 */
public data class Objective(
    val expression: Polynomial,
    val goal: Goal,
    var objective: MPObjective? = null,
) {
    /**
     * Returns the objective value of the best solution found so far. Throws if there is none.
     *
     * It is the optimal objective value if the problem has been solved to
     * optimality.
     *
     * Note: the objective value may be slightly different than what you could
     * compute yourself using `MPVariable::solution_value();` please use the
     * --verify_solution flag to gain confidence about the numerical stability of
     * your solution.
     */
    public val value: Double
        get() =
            (objective ?: throw IllegalStateException("The objective has no value: the model is unsolved or has no solution"))
                .value()

    /**
     * Returns the best objective bound. Throws if there is no solution.
     *
     * In case of minimization, it is a lower bound on the objective value of the
     * optimal integer solution. Only available for discrete problems.
     */
    public val bestBound: Double
        get() =
            (objective ?: throw IllegalStateException("The objective has no value: the model is unsolved or has no solution"))
                .bestBound()

    override fun toString(): String {
        return buildString {
            when (goal) {
                Goal.MIN -> append("min: ")
                Goal.MAX -> append("max: ")
            }
            append(expression.toString())
        }
    }
}

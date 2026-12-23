package io.github.bartlomiejkrawczyk.linearsolver.objective

import com.google.ortools.linearsolver.MPSolver
import io.github.bartlomiejkrawczyk.linearsolver.expression.Polynomial
import io.github.bartlomiejkrawczyk.linearsolver.expression.VariableName
import io.github.bartlomiejkrawczyk.linearsolver.model.OrToolsConfiguration
import io.github.bartlomiejkrawczyk.linearsolver.model.SolverConfiguration
import io.github.bartlomiejkrawczyk.linearsolver.model.SolverConfigurationBuilder

/**
 * Represents the result of solving an optimization problem.
 *
 * It keeps its values when the model is changed and solved again.
 *
 * Provides access to solver status, configuration, and utility methods
 * for inspecting or exporting the solution.
 *
 * Example:
 * ```kotlin
 * val solution = optimization {
 *     val x1 = numVar("x1")
 *     val x2 = numVar("x2")
 *     constraint { x1 + x2 le 10 }
 *     max(x1 + 2*x2)
 * }
 *
 * println("Status: ${solution.status}")
 * println("Objective: ${solution.objectiveValue}")
 * println(solution.exportModelAsLpFormat())
 * ```
 */
public data class Solution(

    /** The solver status (e.g., OPTIMAL, FEASIBLE, INFEASIBLE). */
    public val status: MPSolver.ResultStatus,

    /** The final solver configuration, including solver, variables, and constraints. */
    public val config: SolverConfiguration,

    /** The builder used to create the model. */
    public val builder: SolverConfigurationBuilder,
) : OrToolsConfiguration by config {

    /** Whether there are values to read, which is when [status] is `OPTIMAL` or `FEASIBLE`. */
    val hasSolution: Boolean
        get() = status.hasSolution

    // Copied, because the builder can be changed and solved again.
    private val solvedObjective = builder.objective
    private val solvedConstraints = builder.constraints.toList()
    private val solvedSoftConstraints = builder.softConstraints.map { it.toString() }
    private val values: Map<VariableName, Double>? =
        if (hasSolution) config.variables.associate { VariableName(it.name()) to it.solutionValue() } else null

    private fun requireValues(): Map<VariableName, Double> =
        values ?: throw IllegalStateException("There is no solution: status is $status")

    private fun requireObjective() {
        requireValues()
        check(config.hasObjective) { "The model has no objective" }
    }

    /**
     * Returns the final value of the objective function, including penalties of soft constraints.
     *
     * Throws if there is no solution or no objective.
     */
    val objectiveValue: Double
        get() {
            requireObjective()
            return config.objective.value()
        }

    /** Best proven limit of the objective. Throws if there is no solution or no objective. */
    val bestBound: Double
        get() {
            requireObjective()
            // Continuous solvers do not report a bound, but an optimal value is its own bound.
            return if (optimal && !config.solver.isMip) objectiveValue else config.objective.bestBound()
        }

    /** Returns the value of a variable by its name. Throws if there is no solution. */
    public operator fun get(variableName: String): Double = valueOf(VariableName(variableName))

    /**
     * Evaluates a linear or quadratic expression in this solution. Throws if there is none.
     *
     * Example:
     * ```kotlin
     * println(solution.value(3 * x + y))
     * ```
     */
    public fun value(expression: Polynomial): Double =
        expression.coefficients.entries.sumOf { (name, coefficient) -> coefficient * valueOf(name) } +
                expression.quadraticCoefficients.entries.sumOf { (pair, coefficient) ->
                    coefficient * valueOf(pair.first) * valueOf(pair.second)
                } + expression.constant

    private fun valueOf(name: VariableName): Double =
        requireValues()[name] ?: throw IllegalArgumentException("Unknown variable $name")

    /**
     * Exports the model in LP text format.
     *
     * Example:
     * ```kotlin
     * println(solution.exportModelAsLpFormat())
     * // -> LP model as string representation
     * ```
     *
     * @throws UnsupportedOperationException for models that need SCIP, because the parts only SCIP supports would be missing.
     */
    public fun exportModelAsLpFormat(): String {
        if (config.needsScip) {
            throw UnsupportedOperationException(
                "Models with products of variables, onlyIf, maxOf, minOf or abs cannot be exported in LP format"
            )
        }
        return config.solver.exportModelAsLpFormat()
    }

    val optimal: Boolean
        get() = status == MPSolver.ResultStatus.OPTIMAL

    override fun toString(): String {
        return buildString {
            appendLine("Solution:")
            appendLine("  Status: $status")
            if (config.hasObjective) {
                appendLine("  Objective:")
                appendLine("    ${solvedObjective ?: "min: penalties"}")
                if (hasSolution) appendLine("    value = $objectiveValue")
            }
            if (values == null) return@buildString
            appendLine("  Variables:")
            for ((name, value) in values) appendLine("    $name = $value")
            appendLine("  Constraints:")
            val isContinuous = !config.solver.isMip
            for ((index, constraint) in solvedConstraints.withIndex()) {
                appendLine("    $constraint")
                if (isContinuous) {
                    // Continuous solvers accept only linear constraints, so none is missing from the configuration.
                    appendLine("      dualValue = ${config.constraints[index].dualValue()}")
                    appendLine("      basisStatus = ${config.constraints[index].basisStatus()}")
                }
            }
            for (constraint in solvedSoftConstraints) appendLine("    $constraint")
        }
    }

    public fun print() {
        println(this.toString())
    }
}

internal val MPSolver.ResultStatus.hasSolution: Boolean
    get() = this == MPSolver.ResultStatus.OPTIMAL || this == MPSolver.ResultStatus.FEASIBLE

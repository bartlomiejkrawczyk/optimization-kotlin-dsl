package io.github.bartlomiejkrawczyk.linearsolver.cp

import com.google.ortools.sat.CpSolverStatus
import io.github.bartlomiejkrawczyk.linearsolver.expression.Expression
import io.github.bartlomiejkrawczyk.linearsolver.expression.VariableName
import io.github.bartlomiejkrawczyk.linearsolver.utils.OptimizerStringUtils.formatDouble
import kotlin.time.Duration

/** An immutable snapshot of one solution, or of a search that ended without any. */
public class CpSolution internal constructor(
    /** `OPTIMAL`, `FEASIBLE`, `INFEASIBLE`, or `UNKNOWN` when the search ended too early to tell. */
    public val status: CpSolverStatus,
    private val values: Map<VariableName, Long>?,
    goalValues: List<Double>?,
    private val bound: Double?,
    /** Effort spent on the search, or `null` for solutions reported while it is still running. */
    public val statistics: CpStatistics? = null,
) {
    private val goals: List<Double> = goalValues.orEmpty()
    private val objective: Double? = goals.firstOrNull()

    /**
     * Value of each goal, in the order given to [CpModelBuilder.rankedGoals]. A single objective counts as one goal.
     *
     * Throws if there is no solution. Empty if there is no objective.
     */
    public val goalValues: List<Double>
        get() {
            requireValues()
            return goals
        }

    public val optimal: Boolean
        get() = status == CpSolverStatus.OPTIMAL

    /** Whether there are values to read. */
    public val hasSolution: Boolean
        get() = values != null

    /** Objective value, which is that of the first goal if there are several. Throws if there is no solution or no objective. */
    public val objectiveValue: Double
        get() {
            requireValues()
            return objective ?: throw IllegalStateException("The model has no objective")
        }

    /** Best proven limit of the objective, or of the first ranked goal. Throws if there is no solution or no objective. */
    public val bestBound: Double
        get() {
            requireValues()
            return bound ?: throw IllegalStateException("The model has no objective")
        }

    /** Returns the value of a variable by name. */
    public operator fun get(variableName: String): Long = valueOf(VariableName(variableName))

    /** Evaluates an expression, such as `task.end`, in this solution. */
    public fun value(expression: Expression): Double =
        expression.coefficients.entries.sumOf { (name, coefficient) -> coefficient * valueOf(name) } + expression.constant

    private fun valueOf(name: VariableName): Long =
        requireValues()[name] ?: throw IllegalArgumentException("Unknown variable $name")

    private fun requireValues(): Map<VariableName, Long> =
        values ?: throw IllegalStateException("There is no solution: status is $status")

    override fun toString(): String = buildString {
        appendLine("Solution:")
        appendLine("  Status: $status")
        if (values == null) return@buildString
        if (goals.size > 1) appendLine("  Goals: ${goals.joinToString { formatDouble(it) }}")
        else objective?.let { appendLine("  Objective: ${formatDouble(it)}") }
        appendLine("  Variables:")
        for ((name, value) in values) appendLine("    $name = $value")
    }

    public fun print() {
        println(this)
    }
}

/** Effort spent on a search. */
public data class CpStatistics(
    public val wallTime: Duration,
    public val branches: Long,
    public val conflicts: Long,
) {
    internal operator fun plus(other: CpStatistics) =
        CpStatistics(wallTime + other.wallTime, branches + other.branches, conflicts + other.conflicts)
}

/** Solutions found by [CpModelBuilder.allSolutions]. */
public class CpSolutionSet internal constructor(
    private val solutions: List<CpSolution>,
    /** Whether these are all solutions. False if a limit ended the search early. */
    public val complete: Boolean,
) : List<CpSolution> by solutions {
    override fun toString(): String = "$size solutions" + if (complete) "" else " (incomplete)"
}

/** Lets an [CpModelBuilder.onSolution] listener end the search. */
public class CpSearchControl internal constructor(private val stopSearch: () -> Unit) {

    /** Ends the search. The best solution found so far is returned from `solve()`. */
    public fun stop() {
        stopSearch()
    }
}

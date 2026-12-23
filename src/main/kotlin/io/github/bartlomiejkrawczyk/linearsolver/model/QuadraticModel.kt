package io.github.bartlomiejkrawczyk.linearsolver.model

import com.google.ortools.linearsolver.MPGeneralConstraintProto
import com.google.ortools.linearsolver.MPModelRequest
import com.google.ortools.linearsolver.MPQuadraticConstraint
import com.google.ortools.linearsolver.MPQuadraticObjective
import com.google.ortools.linearsolver.MPSolver
import com.google.ortools.linearsolver.MPSolver.ResultStatus
import com.google.ortools.linearsolver.MPSolverResponseStatus
import com.google.ortools.linearsolver.MPVariable
import io.github.bartlomiejkrawczyk.linearsolver.expression.Polynomial
import io.github.bartlomiejkrawczyk.linearsolver.expression.VariableName
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.DurationUnit

/** SCIP treats 1e20 as infinite, and reports unbounded quadratic objectives as optimal with about that value. */
private const val UNBOUNDED_OBJECTIVE = 1e19

/**
 * The quadratic parts of a model. [MPSolver] cannot hold them, so they are kept here and only joined with its linear
 * part when solving.
 */
internal class QuadraticModel(private val variable: (VariableName) -> MPVariable) {

    private val constraints = mutableListOf<MPGeneralConstraintProto>()
    private var objective: MPQuadraticObjective? = null

    val isEmpty: Boolean
        get() = constraints.isEmpty() && objective == null

    fun addConstraint(name: String?, expression: Polynomial, lowerBound: Double, upperBound: Double) {
        val constraint = MPQuadraticConstraint.newBuilder().setLowerBound(lowerBound).setUpperBound(upperBound)
        for ((variableName, coefficient) in expression.coefficients) {
            constraint.addVarIndex(variable(variableName).index()).addCoefficient(coefficient)
        }
        for ((pair, coefficient) in expression.quadraticCoefficients) {
            constraint.addQvar1Index(variable(pair.first).index())
                .addQvar2Index(variable(pair.second).index())
                .addQcoefficient(coefficient)
        }
        constraints += MPGeneralConstraintProto.newBuilder()
            .setName(name.orEmpty())
            .setQuadraticConstraint(constraint)
            .build()
    }

    fun setObjective(expression: Polynomial) {
        val builder = MPQuadraticObjective.newBuilder()
        for ((pair, coefficient) in expression.quadraticCoefficients) {
            builder.addQvar1Index(variable(pair.first).index())
                .addQvar2Index(variable(pair.second).index())
                .addCoefficient(coefficient)
        }
        objective = builder.build()
    }

    /** Solves the linear part in [solver] together with the quadratic parts, and loads the result into [solver]. */
    fun solve(solver: MPSolver, timeLimit: Duration?, relativeGap: Double?, numThreads: Int?): ResultStatus {
        val model = solver.exportModelToProto().toBuilder().addAllGeneralConstraint(constraints)
        objective?.let { model.setQuadraticObjective(it) }

        val request = MPModelRequest.newBuilder()
            .setModel(model)
            .setSolverType(MPModelRequest.SolverType.SCIP_MIXED_INTEGER_PROGRAMMING)
        // OR-Tools treats 0 as no limit, so shorter limits are rounded up.
        timeLimit?.takeIf { it.isFinite() }?.let {
            request.solverTimeLimitSeconds = it.toDouble(DurationUnit.SECONDS).coerceAtLeast(0.001)
        }
        request.solverSpecificParameters = listOfNotNull(
            relativeGap?.let { "limits/gap = $it" },
            numThreads?.let { "parallel/maxnthreads = $it" },
        ).joinToString("\n")

        val response = MPSolver.solveWithProto(request.build())
        val status = when (response.status) {
            MPSolverResponseStatus.MPSOLVER_OPTIMAL -> ResultStatus.OPTIMAL
            MPSolverResponseStatus.MPSOLVER_FEASIBLE -> ResultStatus.FEASIBLE
            MPSolverResponseStatus.MPSOLVER_INFEASIBLE -> return ResultStatus.INFEASIBLE
            MPSolverResponseStatus.MPSOLVER_UNBOUNDED -> return ResultStatus.UNBOUNDED
            MPSolverResponseStatus.MPSOLVER_NOT_SOLVED -> return ResultStatus.NOT_SOLVED
            MPSolverResponseStatus.MPSOLVER_ABNORMAL -> return ResultStatus.ABNORMAL
            else -> throw IllegalStateException("SCIP rejected the model: ${response.status} ${response.statusStr}")
        }
        if (abs(response.objectiveValue) >= UNBOUNDED_OBJECTIVE) return ResultStatus.UNBOUNDED
        check(solver.loadSolutionFromProto(response)) { "The solution of SCIP could not be loaded" }
        return status
    }
}

package io.github.bartlomiejkrawczyk.linearsolver.model

import com.google.ortools.linearsolver.MPAbsConstraint
import com.google.ortools.linearsolver.MPArrayWithConstantConstraint
import com.google.ortools.linearsolver.MPConstraintProto
import com.google.ortools.linearsolver.MPGeneralConstraintProto
import com.google.ortools.linearsolver.MPIndicatorConstraint
import com.google.ortools.linearsolver.MPModelRequest
import com.google.ortools.linearsolver.MPQuadraticConstraint
import com.google.ortools.linearsolver.MPQuadraticObjective
import com.google.ortools.linearsolver.MPSolver
import com.google.ortools.linearsolver.MPSolver.ResultStatus
import com.google.ortools.linearsolver.MPSolverResponseStatus
import com.google.ortools.linearsolver.MPVariableProto
import io.github.bartlomiejkrawczyk.linearsolver.expression.BooleanLiteral
import io.github.bartlomiejkrawczyk.linearsolver.expression.Expression
import io.github.bartlomiejkrawczyk.linearsolver.expression.Polynomial
import io.github.bartlomiejkrawczyk.linearsolver.expression.VariableName
import kotlin.math.abs
import kotlin.time.Duration
import kotlin.time.DurationUnit

/** SCIP treats 1e20 as infinite, and reports unbounded quadratic objectives as optimal with about that value. */
private const val UNBOUNDED_OBJECTIVE = 1e19

/**
 * The parts of a model that only SCIP can solve: products, conditions, and exact `max`, `min` and `abs`.
 *
 * [MPSolver] cannot hold them, so they are kept here and only joined with its linear part when solving. Hidden helper
 * variables are numbered after the [declaredCount] variables of [MPSolver], and never leave this class.
 */
internal class ScipModel(
    private val declaredCount: Int,
    private val indexOf: (VariableName) -> Int,
) {
    private val hiddenVariables = mutableListOf<MPVariableProto>()
    private val linearConstraints = mutableListOf<MPConstraintProto>()
    private val generalConstraints = mutableListOf<MPGeneralConstraintProto>()
    private var objective: MPQuadraticObjective? = null

    val isEmpty: Boolean
        get() = generalConstraints.isEmpty() && objective == null

    /** Requires [expression], without its constant, to lie between the bounds. */
    fun addQuadratic(name: String?, expression: Polynomial, lowerBound: Double, upperBound: Double) {
        addProducts(name, terms(expression), expression, lowerBound, upperBound)
    }

    private fun addProducts(
        name: String?,
        linear: Map<Int, Double>,
        products: Polynomial,
        lowerBound: Double,
        upperBound: Double,
    ) {
        val constraint = MPQuadraticConstraint.newBuilder().setLowerBound(lowerBound).setUpperBound(upperBound)
        for ((index, coefficient) in linear) constraint.addVarIndex(index).addCoefficient(coefficient)
        for ((pair, coefficient) in products.quadraticCoefficients) {
            constraint.addQvar1Index(indexOf(pair.first)).addQvar2Index(indexOf(pair.second)).addQcoefficient(coefficient)
        }
        add(name) { setQuadraticConstraint(constraint) }
    }

    /** Requires [expression], without its constant, to lie between the bounds when all [conditions] are true. */
    fun addConditional(
        name: String?,
        expression: Polynomial,
        lowerBound: Double,
        upperBound: Double,
        conditions: List<BooleanLiteral>,
    ) {
        // Indicators only accept linear constraints, so products are moved to a variable of their own.
        val limited = if (expression.quadraticCoefficients.isEmpty()) {
            terms(expression)
        } else {
            val value = hiddenVariable()
            addProducts(name = null, terms(expression) + (value to -1.0), expression, lowerBound = 0.0, upperBound = 0.0)
            mapOf(value to 1.0)
        }
        // An indicator only accepts one condition.
        val single = conditions.singleOrNull()
        val (switch, switchValue) = if (single == null) {
            allTrue(conditions) to 1
        } else {
            indexOf(single.coefficients.keys.single()) to (if (single.constant == 0.0) 1 else 0)
        }
        val indicator = MPIndicatorConstraint.newBuilder()
            .setVarIndex(switch)
            .setVarValue(switchValue)
            .setConstraint(linear(limited, lowerBound, upperBound))
        add(name) { setIndicatorConstraint(indicator) }
    }

    /** Returns a hidden boolean that must be true when all [conditions] are. */
    private fun allTrue(conditions: List<BooleanLiteral>): Int {
        val result = hiddenVariable(lowerBound = 0.0, upperBound = 1.0, isInteger = true)
        val terms = mutableMapOf(result to 1.0)
        for (condition in conditions) {
            for ((index, coefficient) in terms(condition)) terms.merge(index, -coefficient, Double::plus)
        }
        // result >= sum(conditions) - (n - 1)
        val limit = conditions.sumOf { it.constant } - (conditions.size - 1)
        linearConstraints += linear(terms, limit, Double.POSITIVE_INFINITY)
        return result
    }

    fun addDefinition(definition: Definition) {
        val result = indexOf(definition.result.name)
        val operands = definition.operands.map { operand(it) }.distinct()
        when (definition.function) {
            ExactFunction.ABS -> add {
                setAbsConstraint(MPAbsConstraint.newBuilder().setVarIndex(operands.single()).setResultantVarIndex(result))
            }

            ExactFunction.MAX -> add { setMaxConstraint(array(operands, result)) }
            ExactFunction.MIN -> add { setMinConstraint(array(operands, result)) }
        }
    }

    private fun array(operands: List<Int>, result: Int) =
        MPArrayWithConstantConstraint.newBuilder().addAllVarIndex(operands).setResultantVarIndex(result)

    /** Returns a variable equal to [expression], which is hidden unless the expression is a plain variable. */
    private fun operand(expression: Expression): Int {
        val terms = terms(expression)
        val constant = expression.constant
        if (terms.isEmpty()) return hiddenVariable(lowerBound = constant, upperBound = constant)
        val plain = terms.entries.singleOrNull()?.takeIf { it.value == 1.0 && constant == 0.0 }
        if (plain != null) return plain.key
        val result = hiddenVariable()
        linearConstraints += linear(terms + (result to -1.0), -constant, -constant)
        return result
    }

    fun setObjective(expression: Polynomial) {
        val builder = MPQuadraticObjective.newBuilder()
        for ((pair, coefficient) in expression.quadraticCoefficients) {
            builder.addQvar1Index(indexOf(pair.first)).addQvar2Index(indexOf(pair.second)).addCoefficient(coefficient)
        }
        objective = builder.build()
    }

    private fun terms(expression: Polynomial): Map<Int, Double> =
        expression.coefficients.filterValues { it != 0.0 }.mapKeys { indexOf(it.key) }

    private fun linear(terms: Map<Int, Double>, lowerBound: Double, upperBound: Double): MPConstraintProto =
        MPConstraintProto.newBuilder()
            .addAllVarIndex(terms.keys)
            .addAllCoefficient(terms.values)
            .setLowerBound(lowerBound)
            .setUpperBound(upperBound)
            .build()

    private fun hiddenVariable(
        lowerBound: Double = Double.NEGATIVE_INFINITY,
        upperBound: Double = Double.POSITIVE_INFINITY,
        isInteger: Boolean = false,
    ): Int {
        hiddenVariables += MPVariableProto.newBuilder()
            .setLowerBound(lowerBound)
            .setUpperBound(upperBound)
            .setIsInteger(isInteger)
            .build()
        return declaredCount + hiddenVariables.lastIndex
    }

    private fun add(name: String? = null, build: MPGeneralConstraintProto.Builder.() -> Unit) {
        generalConstraints += MPGeneralConstraintProto.newBuilder().setName(name.orEmpty()).apply(build).build()
    }

    /** Solves the linear part in [solver] together with this part, and loads the result into [solver]. */
    fun solve(solver: MPSolver, timeLimit: Duration?, relativeGap: Double?, numThreads: Int?): ResultStatus {
        val model = solver.exportModelToProto().toBuilder()
            .addAllVariable(hiddenVariables)
            .addAllConstraint(linearConstraints)
            .addAllGeneralConstraint(generalConstraints)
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
        // The solver does not know the hidden variables, which come last.
        val visible = response.toBuilder()
            .clearVariableValue()
            .addAllVariableValue(response.variableValueList.take(declaredCount))
            .build()
        check(solver.loadSolutionFromProto(visible)) { "The solution of SCIP could not be loaded" }
        return status
    }
}

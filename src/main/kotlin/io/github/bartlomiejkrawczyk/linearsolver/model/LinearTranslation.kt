package io.github.bartlomiejkrawczyk.linearsolver.model

import com.google.ortools.Loader
import com.google.ortools.linearsolver.MPConstraint
import com.google.ortools.linearsolver.MPSolver
import com.google.ortools.linearsolver.MPSolverParameters
import com.google.ortools.linearsolver.MPVariable
import io.github.bartlomiejkrawczyk.linearsolver.constraint.Constraint
import io.github.bartlomiejkrawczyk.linearsolver.constraint.Relationship
import io.github.bartlomiejkrawczyk.linearsolver.constraint.SoftConstraint
import io.github.bartlomiejkrawczyk.linearsolver.expression.BooleanVariable
import io.github.bartlomiejkrawczyk.linearsolver.expression.IntegerVariable
import io.github.bartlomiejkrawczyk.linearsolver.expression.NumericVariable
import io.github.bartlomiejkrawczyk.linearsolver.expression.Parameter
import io.github.bartlomiejkrawczyk.linearsolver.expression.QuadraticExpression
import io.github.bartlomiejkrawczyk.linearsolver.expression.Variable
import io.github.bartlomiejkrawczyk.linearsolver.expression.VariableName
import io.github.bartlomiejkrawczyk.linearsolver.expression.combine
import io.github.bartlomiejkrawczyk.linearsolver.objective.Goal
import io.github.bartlomiejkrawczyk.linearsolver.objective.Objective
import io.github.bartlomiejkrawczyk.linearsolver.objective.hasSolution
import io.github.bartlomiejkrawczyk.linearsolver.solver.SolverType
import java.util.Collections
import java.util.WeakHashMap
import kotlin.time.Duration

/**
 * Keeps each solver alive while any of its variables, constraints or its objective is still in use.
 *
 * They point into memory that Java frees together with the solver, and reading them afterwards crashes the JVM.
 */
private val solverOfHandle: MutableMap<Any, MPSolver> = Collections.synchronizedMap(WeakHashMap())

/**
 * A model translated to OR-Tools. Creating and solving it does not change the variables, constraints and objective it
 * was made from, so that several variants of a model can be tried.
 */
internal class LinearTranslation(
    private val type: SolverType,
    variables: List<Variable>,
    constraints: List<Constraint>,
    softConstraints: List<SoftConstraint>,
    definitions: List<Definition>,
    objective: Objective?,
    hints: Map<VariableName, Double>,
    private val timeLimit: Duration?,
    private val numThreads: Int?,
) {
    private val solver: MPSolver
    private val nativeVariables: Map<VariableName, MPVariable>

    /** Variables that measure violations of soft constraints. They are not part of [config]. */
    private val hiddenVariables = mutableMapOf<VariableName, MPVariable>()

    /** The parts of the model that [MPSolver] cannot hold. */
    val scip: ScipModel

    /** The native constraint of each constraint, or `null` for those in [scip]. */
    val constraints: List<MPConstraint?>

    /** The native constraint of each soft constraint, or `null` for those in [scip]. */
    val softConstraints: List<MPConstraint?>

    /** The variables that add up to the violation of each soft constraint. */
    private val violations: List<List<MPVariable>>

    val config: SolverConfiguration

    init {
        check(variables.isNotEmpty()) { "At least one variable must be provided" }

        // load native libs once
        Loader.loadNativeLibraries()

        solver = MPSolver.createSolver(type.name)
            ?: throw IllegalStateException("Could not create solver of type: $type")
        numThreads?.let { solver.setNumThreads(it) }
        // OR-Tools treats 0 ms as no limit, so shorter limits are rounded up.
        timeLimit?.takeIf { it.isFinite() }?.let { solver.setTimeLimit(it.inWholeMilliseconds.coerceAtLeast(1)) }

        nativeVariables = variables.associate { it.name to create(it) }
        // Created before anything else, because ScipModel numbers its own variables after all of these.
        val slacks = softConstraints.mapIndexed { index, soft -> createSlacks(index, soft.constraint.relationship) }
        violations = slacks.map { it.values.toList() }
        scip = ScipModel(declaredCount = variables.size + hiddenVariables.size) { declared(it).index() }
        this.constraints = constraints.map { create(it) }
        this.softConstraints = softConstraints.zip(slacks) { soft, slack -> create(soft.constraint, slack.keys) }
        definitions.forEach { scip.addDefinition(it) }
        // CLP fails on models without constraints, so it gets one that allows everything.
        if (constraints.isEmpty() && softConstraints.isEmpty() && (type == SolverType.CLP || type == SolverType.CLP_LINEAR_PROGRAMMING)) {
            solver.makeConstraint(Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY)
        }
        objective?.let { create(it) }
        val direction = if (objective?.goal == Goal.MAX) -1 else 1
        for ((soft, slack) in softConstraints.zip(violations)) {
            for (variable in slack) solver.objective().setCoefficient(variable, direction * soft.penalty)
        }
        if (hints.isNotEmpty()) {
            solver.setHint(hints.keys.map { declared(it) }.toTypedArray(), hints.values.toDoubleArray())
        }

        check(scip.isEmpty || type == SolverType.SCIP || type == SolverType.SCIP_MIXED_INTEGER_PROGRAMMING) {
            "Only SCIP supports products of variables, onlyIf, maxOf, minOf and abs, but the solver is $type"
        }
        config = SolverConfiguration(
            solver = solver,
            variables = nativeVariables.values.toList(),
            constraints = this.constraints.filterNotNull() + this.softConstraints.filterNotNull(),
            objective = solver.objective(),
        )
        config.needsScip = !scip.isEmpty
        config.hasObjective = objective != null || softConstraints.isNotEmpty()
        for (handle in config.variables + config.constraints + config.objective) solverOfHandle[handle] = solver
    }

    // OR-Tools silently ignores terms with a null variable, which would change the model.
    private fun declared(name: VariableName): MPVariable =
        nativeVariables[name] ?: hiddenVariables[name] ?: throw IllegalStateException("Variable $name is used but was never declared")

    private fun create(variable: Variable): MPVariable = when (variable) {
        is IntegerVariable -> solver.makeIntVar(variable.lowerBound, variable.upperBound, variable.name.value)
        is NumericVariable -> solver.makeNumVar(variable.lowerBound, variable.upperBound, variable.name.value)
        is BooleanVariable -> solver.makeBoolVar(variable.name.value)
        else -> throw IllegalStateException("Unsupported variable type: ${variable::class}")
    }

    /** Creates the variables to subtract from a soft constraint, with the sign that relaxes it. */
    private fun createSlacks(index: Int, relationship: Relationship): Map<Parameter, MPVariable> {
        fun slack(side: String, sign: Double): Pair<Parameter, MPVariable> {
            val name = VariableName("_violation$index.$side")
            val variable = solver.makeNumVar(0.0, Double.POSITIVE_INFINITY, name.value)
            hiddenVariables[name] = variable
            return Parameter(name, sign) to variable
        }
        return buildMap {
            if (relationship != Relationship.GREATER_EQUALS) this += slack("above", -1.0)
            if (relationship != Relationship.LESS_EQUALS) this += slack("below", 1.0)
        }
    }

    private fun create(constraint: Constraint, slacks: Collection<Parameter> = emptyList()): MPConstraint? {
        val hard = combine(constraint.left, constraint.right, sign = -1.0)
        val expression = slacks.fold(hard) { relaxed, slack -> relaxed + slack }.withoutZeros()
        val limit = constraint.right.constant - constraint.left.constant
        val lowerBound = if (constraint.relationship == Relationship.LESS_EQUALS) Double.NEGATIVE_INFINITY else limit
        val upperBound = when (constraint.relationship) {
            Relationship.GREATER_EQUALS -> Double.POSITIVE_INFINITY
            Relationship.WITHIN -> (constraint.upperBound ?: Double.POSITIVE_INFINITY) - constraint.left.constant
            else -> limit
        }

        if (constraint.conditions.isNotEmpty()) {
            scip.addConditional(constraint.name, expression, lowerBound, upperBound, constraint.conditions)
            return null
        }
        if (expression.quadraticCoefficients.isNotEmpty()) {
            scip.addQuadratic(constraint.name, expression, lowerBound, upperBound)
            return null
        }
        val native = if (constraint.name != null) {
            solver.makeConstraint(lowerBound, upperBound, constraint.name)
        } else {
            solver.makeConstraint(lowerBound, upperBound)
        }
        for ((name, coefficient) in expression.coefficients) native.setCoefficient(declared(name), coefficient)
        return native
    }

    private fun create(objective: Objective) {
        val native = solver.objective()
        when (objective.goal) {
            Goal.MIN -> native.setMinimization()
            Goal.MAX -> native.setMaximization()
        }
        val expression = combine(QuadraticExpression(), objective.expression, sign = 1.0)
        for ((name, coefficient) in expression.coefficients) native.setCoefficient(declared(name), coefficient)
        native.setOffset(expression.constant)
        val products = expression.withoutZeros()
        if (products.quadraticCoefficients.isNotEmpty()) scip.setObjective(products)
    }

    private fun QuadraticExpression.withoutZeros() = copy(
        quadraticCoefficients = quadraticCoefficients.filterValues { it != 0.0 },
        coefficients = coefficients.filterValues { it != 0.0 },
    )

    /** How much each soft constraint is violated. Only available after a solve with a solution. */
    fun violations(): List<Double> = violations.map { slack -> slack.sumOf { it.solutionValue() }.coerceAtLeast(0.0) }

    fun solve(relativeGap: Double?, tolerance: Double): MPSolver.ResultStatus =
        if (scip.isEmpty) solveLinear(relativeGap, tolerance)
        else scip.solve(solver, timeLimit, relativeGap, numThreads)

    private fun solveLinear(relativeGap: Double?, tolerance: Double): MPSolver.ResultStatus {
        val parameters = MPSolverParameters()
        relativeGap?.let { parameters.setDoubleParam(MPSolverParameters.DoubleParam.RELATIVE_MIP_GAP, it) }
        val status = try {
            solver.solve(parameters)
        } catch (exception: IllegalArgumentException) {
            // The Java enum lacks some statuses, which SAT returns for unbounded models.
            throw IllegalStateException(
                "$type could not solve the model and returned an unknown status. " +
                        "The model may be unbounded: check the bounds of its variables.",
                exception,
            )
        }
        // Verify that the solution satisfies all constraints (when using solvers
        // others than GLOP_LINEAR_PROGRAMMING, this is highly recommended!).
        // Without a solution there is nothing to verify, and the native call would crash the JVM.
        if (status.hasSolution) {
            solver.verifySolution(/* tolerance= */ tolerance, /* log_errors= */ true)
        }
        return status
    }
}

package io.github.bartlomiejkrawczyk.linearsolver.model

import com.google.ortools.linearsolver.MPSolver
import io.github.bartlomiejkrawczyk.linearsolver.OptimizerDslMarker
import io.github.bartlomiejkrawczyk.linearsolver.constraint.Constraint
import io.github.bartlomiejkrawczyk.linearsolver.constraint.ConstraintBuilder
import io.github.bartlomiejkrawczyk.linearsolver.constraint.ConstraintScope
import io.github.bartlomiejkrawczyk.linearsolver.constraint.Relationship
import io.github.bartlomiejkrawczyk.linearsolver.constraint.SoftConstraint
import io.github.bartlomiejkrawczyk.linearsolver.constraint.requirePenalty
import io.github.bartlomiejkrawczyk.linearsolver.expression.*
import io.github.bartlomiejkrawczyk.linearsolver.objective.Goal
import io.github.bartlomiejkrawczyk.linearsolver.objective.Objective
import io.github.bartlomiejkrawczyk.linearsolver.objective.ObjectiveBuilder
import io.github.bartlomiejkrawczyk.linearsolver.objective.RankedGoal
import io.github.bartlomiejkrawczyk.linearsolver.objective.RankedGoalsBuilder
import io.github.bartlomiejkrawczyk.linearsolver.objective.Solution
import io.github.bartlomiejkrawczyk.linearsolver.objective.hasSolution
import io.github.bartlomiejkrawczyk.linearsolver.objective.provenBound
import io.github.bartlomiejkrawczyk.linearsolver.solver.SolverType
import io.github.bartlomiejkrawczyk.linearsolver.tensor.NamedTensor
import io.github.bartlomiejkrawczyk.linearsolver.tensor.buildTensor
import io.github.bartlomiejkrawczyk.linearsolver.utils.OptimizerStringUtils.formatDouble
import kotlin.time.Duration
import kotlin.time.TimeSource

/** Relative rounding margin when an earlier goal becomes a limit, so that its own solution stays allowed. */
private const val GOAL_MARGIN = 1e-6

public fun <T> cartesianProduct(lists: List<List<T>>): Sequence<List<T>> {
    return lists.fold(sequenceOf(emptyList())) { acc, list ->
        acc.flatMap { partial -> list.asSequence().map { element -> partial + element } }
    }
}

/**
 * Builder class for configuring and constructing optimization problems.
 *
 * Provides a fluent DSL for defining decision variables, constraints, and objectives.
 *
 * Example:
 * ```kotlin
 * val solverConfig = SolverConfigurationBuilder().apply {
 *     val x1 = numVar("x1", lowerBound = 0.0)
 *     val x2 = numVar("x2", lowerBound = 0.0)
 *
 *     constraint { 3*x1 + 2*x2 le 10 }
 *     constraint { x1 + x2 ge 4 }
 *
 *     max { 5*x1 + 3*x2 }
 * }.build()
 * ```
 */
@OptimizerDslMarker
public open class SolverConfigurationBuilder : ConstraintScope() {

    // -------------------------------------------------------------------------
    // Configuration properties
    // -------------------------------------------------------------------------

    /**
     * Numerical tolerance for solver convergence.
     * Default is `1e-7`.
     */
    public var tolerance: Double = 1e-7

    /**
     * The solver type to use for optimization (e.g., SCIP, CBC, GLOP).
     *
     * default: [SolverType.SCIP_MIXED_INTEGER_PROGRAMMING]
     */
    public var solver: SolverType? = SolverType.SCIP_MIXED_INTEGER_PROGRAMMING

    /**
     * The underlying OR-Tools solver instance.
     *
     * Set by [build], and by [solve] if there is a solution.
     */
    public var solverInstance: MPSolver? = null

    /**
     * The status of the last solve operation.
     */
    public var status: MPSolver.ResultStatus? = null

    /**
     * The number of threads to be used by the solver.
     */
    public var numThreads: Int? = null

    /**
     * Longest time to search. Without a limit, the search runs until it is conclusive.
     *
     * If the limit ends the search, the status is `FEASIBLE` when a solution was found and `NOT_SOLVED` otherwise.
     */
    public var timeLimit: Duration? = null
        set(value) {
            require(value == null || value.isPositive()) { "Time limit must be positive, but was $value" }
            field = value
        }

    /**
     * Stops once the objective is proven to be within this fraction of the best possible value.
     *
     * For example, 0.05 accepts a solution about 5% worse. Its status is still `OPTIMAL`.
     * Only applies to integer problems.
     */
    public var relativeGap: Double? = null
        set(value) {
            require(value == null || value >= 0) { "Relative gap must not be negative, but was $value" }
            field = value
        }

    /**
     * Sequence number used for auto-generated variable names (x1, x2, ...).
     */
    public var sequence: Int = 1

    /**
     * The optimization objective (either MIN or MAX). Setting it replaces the goals of [rankedGoals].
     */
    public var objective: Objective? = null
        set(value) {
            field = value
            goals = emptyList()
        }

    private var goals: List<RankedGoal<Polynomial>> = emptyList()

    internal val goalDescriptions: List<String>
        get() = goals.map { it.toString() }

    /**
     * All registered variables in the model, keyed by their [VariableName].
     */
    public var variables: MutableMap<VariableName, Variable> = mutableMapOf()

    /** List of all constraints in the model. */
    public var constraints: MutableList<Constraint> = mutableListOf()

    private val definitions = mutableListOf<Definition>()

    internal val softConstraints = mutableListOf<SoftConstraint>()

    private val hints = mutableMapOf<VariableName, Double>()

    /**
     * Suggests a starting value, which can speed up large integer models. The last hint for a variable wins.
     *
     * Hints do not change which solutions are allowed, and can be given for only some variables.
     * SCIP and SAT start from a hinted solution. Other solvers may ignore hints.
     *
     * Example:
     * ```kotlin
     * trucks hint 12
     * ```
     */
    public infix fun Variable.hint(value: Number) {
        require(value.toDouble().isFinite()) { "Hint for $name must be a finite number, but was $value" }
        hints[name] = value.toDouble()
    }

    /** Suggests a starting value, which can speed up large integer models. The last hint for a variable wins. */
    public infix fun BooleanVariable.hint(value: Boolean) {
        hint(if (value) 1 else 0)
    }

    /**
     * Sets the solver type.
     *
     * Example:
     * ```kotlin
     * solver(SolverType.GLOP_LINEAR_PROGRAMMING)
     * ```
     */
    public fun solver(type: SolverType) {
        this.solver = type
    }

    /**
     * Resets the builder state, clearing all variables, constraints, and objectives.
     */
    public fun clear() {
        solverInstance = null
        status = null
        sequence = 1
        objective = null
        variables = mutableMapOf()
        constraints = mutableListOf()
        hints.clear()
        definitions.clear()
        softConstraints.clear()
    }

    // -------------------------------------------------------------------------
    // Variable definitions
    // -------------------------------------------------------------------------

    /**
     * Defines an integer decision variable.
     *
     * Example:
     * ```kotlin
     * val x1 = intVar("x1", lowerBound = 0, upperBound = 10)
     * // -> 0 <= x1 <= 10 (integer)
     * ```
     */
    public fun intVar(
        name: String? = null,
        lowerBound: Number = Double.NEGATIVE_INFINITY,
        upperBound: Number = Double.POSITIVE_INFINITY,
    ): IntegerVariable {
        val variableName = name ?: "x${sequence++}"
        val variable = IntegerVariable(
            name = VariableName(variableName),
            lowerBound = lowerBound.toDouble(),
            upperBound = upperBound.toDouble(),
        )
        if (variables.containsKey(variable.name)) {
            throw IllegalArgumentException("Variable with name ${variable.name} already exists")
        }
        variables[variable.name] = variable
        return variable
    }

    /**
     * Defines a continuous (numeric) decision variable with optional bounds.
     *
     * Example:
     * ```kotlin
     * val x2 = numVar("x2", lowerBound = 0.0)
     * // -> x2 >= 0 (continuous)
     * ```
     */
    public fun numVar(
        name: String? = null,
        lowerBound: Number = Double.NEGATIVE_INFINITY,
        upperBound: Number = Double.POSITIVE_INFINITY,
    ): NumericVariable {
        val variableName = name ?: "x${sequence++}"
        val variable = NumericVariable(
            name = VariableName(variableName),
            lowerBound = lowerBound.toDouble(),
            upperBound = upperBound.toDouble(),
        )
        if (variables.containsKey(variable.name)) {
            throw IllegalArgumentException("Variable with name ${variable.name} already exists")
        }
        variables[variable.name] = variable
        return variable
    }

    /**
     * Defines a boolean (0-1) decision variable.
     *
     * Example:
     * ```kotlin
     * val y = boolVar("y")
     * // -> y ∈ {0, 1}
     * ```
     */
    public fun boolVar(
        name: String? = null,
    ): BooleanVariable {
        val variableName = name ?: "x${sequence++}"
        val variable = BooleanVariable(
            name = VariableName(variableName),
        )
        if (variables.containsKey(variable.name)) {
            throw IllegalArgumentException("Variable with name ${variable.name} already exists")
        }
        variables[variable.name] = variable
        return variable
    }

    // -------------------------------------------------------------------------
    // Vector and tensor variable creation
    // -------------------------------------------------------------------------

    /**
     * Creates a vector of boolean variables.
     *
     * Example:
     * ```kotlin
     * val items = vectorBoolVar(listOf("a", "b", "c"), namePrefix = "y")
     * // -> y_a, y_b, y_c ∈ {0, 1}
     * ```
     */
    public fun <T> vectorBoolVar(
        vectorKeys: List<T>,
        namePrefix: String? = null,
    ): NamedTensor<T, BooleanVariable> {
        return vectorVar(
            vectorKeys = vectorKeys,
            namePrefix = namePrefix,
            variableProvider = { name ->
                boolVar(
                    name = name,
                )
            }
        )
    }

    /**
     * Creates a vector of integer variables.
     *
     * Example:
     * ```kotlin
     * val x = vectorIntVar(listOf("a", "b"), namePrefix = "x", lowerBound = 0)
     * // -> x_a, x_b are integer >= 0
     * ```
     */
    public fun <T> vectorIntVar(
        vectorKeys: List<T>,
        namePrefix: String? = null,
        lowerBound: Number = Double.NEGATIVE_INFINITY,
        upperBound: Number = Double.POSITIVE_INFINITY,
    ): NamedTensor<T, IntegerVariable> {
        return vectorVar(
            vectorKeys = vectorKeys,
            namePrefix = namePrefix,
            variableProvider = { name ->
                intVar(
                    name = name,
                    lowerBound = lowerBound,
                    upperBound = upperBound,
                )
            }
        )
    }

    /**
     * Creates a vector of numeric variables.
     *
     * Example:
     * ```kotlin
     * val x = vectorNumVar(listOf("a", "b", "c"), namePrefix = "x", lowerBound = 0.0)
     * // -> x_a, x_b, x_c >= 0
     * ```
     */
    public fun <T> vectorNumVar(
        vectorKeys: List<T>,
        namePrefix: String? = null,
        lowerBound: Number = Double.NEGATIVE_INFINITY,
        upperBound: Number = Double.POSITIVE_INFINITY,
    ): NamedTensor<T, NumericVariable> {
        return vectorVar(
            vectorKeys = vectorKeys,
            namePrefix = namePrefix,
            variableProvider = { name ->
                numVar(
                    name = name,
                    lowerBound = lowerBound,
                    upperBound = upperBound,
                )
            }
        )
    }

    /**
     * Generic method to build a vector variable tensor using a custom provider.
     *
     * Example:
     * ```kotlin
     * val x = vectorVar(listOf("i1", "i2")) { name -> numVar(name, lowerBound = 0.0) }
     * ```
     */
    public fun <T, V : Variable> vectorVar(
        vectorKeys: List<T>,
        namePrefix: String? = null,
        variableProvider: (String) -> V,
    ): NamedTensor<T, V> {
        return tensorVar(
            tensorKeys = listOf(vectorKeys),
            namePrefix = namePrefix,
            variableProvider = variableProvider,
        )
    }

    /**
     * Creates a tensor (multi-dimensional array) of boolean variables.
     *
     * Example:
     * ```kotlin
     * val y = tensorBoolVar(listOf(listOf("i1", "i2"), listOf("j1", "j2")), namePrefix = "y")
     * // -> y_i1_j1, y_i1_j2,
     * //    y_i2_j1, y_i2_j2
     * ```
     */
    public fun <T> tensorBoolVar(
        tensorKeys: List<List<T>>,
        namePrefix: String? = null,
    ): NamedTensor<T, BooleanVariable> {
        return tensorVar(
            tensorKeys = tensorKeys,
            namePrefix = namePrefix,
            variableProvider = { name ->
                boolVar(
                    name = name,
                )
            }
        )
    }

    /**
     * Creates a tensor (multi-dimensional array) of integer variables.
     *
     * Example:
     * ```kotlin
     * val y = tensorIntVar(listOf(listOf("i1", "i2"), listOf("j1", "j2")), namePrefix = "y")
     * // -> y_i1_j1, y_i1_j2,
     * //    y_i2_j1, y_i2_j2
     * ```
     */
    public fun <T> tensorIntVar(
        tensorKeys: List<List<T>>,
        namePrefix: String? = null,
        lowerBound: Number = Double.NEGATIVE_INFINITY,
        upperBound: Number = Double.POSITIVE_INFINITY,
    ): NamedTensor<T, IntegerVariable> {
        return tensorVar(
            tensorKeys = tensorKeys,
            namePrefix = namePrefix,
            variableProvider = { name ->
                intVar(
                    name = name,
                    lowerBound = lowerBound,
                    upperBound = upperBound,
                )
            }
        )
    }

    /**
     * Creates a tensor (multi-dimensional array) of numeric variables.
     *
     * Example:
     * ```kotlin
     * val y = tensorNumVar(listOf(listOf("i1", "i2"), listOf("j1", "j2")), namePrefix = "y")
     * // -> y_i1_j1, y_i1_j2,
     * //    y_i2_j1, y_i2_j2
     * ```
     */
    public fun <T> tensorNumVar(
        tensorKeys: List<List<T>>,
        namePrefix: String? = null,
        lowerBound: Number = Double.NEGATIVE_INFINITY,
        upperBound: Number = Double.POSITIVE_INFINITY,
    ): NamedTensor<T, NumericVariable> {
        return tensorVar(
            tensorKeys = tensorKeys,
            namePrefix = namePrefix,
            variableProvider = { name ->
                numVar(
                    name = name,
                    lowerBound = lowerBound,
                    upperBound = upperBound,
                )
            }
        )
    }

    /**
     * Generic tensor builder for arbitrary variable types.
     */
    public fun <T, V : Variable> tensorVar(
        tensorKeys: List<List<T>>,
        namePrefix: String? = null,
        variableProvider: (String) -> V,
    ): NamedTensor<T, V> {
        return buildTensor(tensorKeys, namePrefix, variableProvider)
    }

    // -------------------------------------------------------------------------
    // Boolean combinators
    // -------------------------------------------------------------------------

    /**
     * Creates a boolean variable representing the logical NOT of a variable.
     *
     * Example:
     * ```kotlin
     * val (notY, constraint) = notVar(y)
     * // -> notY = 1 - y
     * ```
     */
    public fun notVar(other: BooleanVariable, name: String? = null): Pair<BooleanVariable, Constraint> {
        val newVariable = boolVar(name = name)
        val constraint = constraint {
            newVariable eq 1 - other
        }
        return newVariable to constraint
    }

    /**
     * Defines a variable representing logical AND of two boolean variables.
     *
     * Example:
     * ```kotlin
     * val (z, constraints) = andVar(x1, x2)
     * // -> z = x1 AND x2
     * ```
     */
    public fun andVar(
        first: BooleanVariable,
        second: BooleanVariable,
        name: String? = null,
    ): Pair<BooleanVariable, List<Constraint>> {
        val newVariable = boolVar(name = name)
        val constraints = listOf(
            constraint { newVariable le first },
            constraint { newVariable le second },
            constraint { newVariable ge first + second - 1 },
        )
        return newVariable to constraints
    }

    /**
     * Creates a boolean variable representing the logical AND of two or more variables.
     *
     * Example:
     * ```kotlin
     * val (z, constraints) = andVar(x1, x2, x3)
     * // -> z <= xi for all i
     * // -> z >= sum(xi) - (n - 1)
     * ```
     */
    public fun andVar(
        vararg variables: BooleanVariable,
        name: String? = null,
    ): Pair<BooleanVariable, List<Constraint>> {
        val newVariable = boolVar(name = name)
        val constraints = variables.map { variable ->
            constraint { newVariable le variable }
        }.toMutableList()
        constraints += constraint {
            newVariable ge variables.sum() - (variables.size - 1)
        }
        return newVariable to constraints
    }

    /**
     * Defines a variable representing logical OR of two boolean variables.
     *
     * Example:
     * ```kotlin
     * val (z, constraints) = orVar(x1, x2)
     * // -> z = x1 OR x2
     * ```
     */
    public fun orVar(
        first: BooleanVariable,
        second: BooleanVariable,
        name: String? = null,
    ): Pair<BooleanVariable, List<Constraint>> {
        val newVariable = boolVar(name = name)
        val constraints = listOf(
            constraint { newVariable ge first },
            constraint { newVariable ge second },
            constraint { newVariable le first + second },
        )
        return newVariable to constraints
    }

    /**
     * Creates a boolean variable representing the logical OR of two or more variables.
     *
     * Example:
     * ```kotlin
     * val (z, constraints) = orVar(x1, x2, x3)
     * // -> z >= xi for all i
     * // -> z <= sum(xi)
     * ```
     */
    public fun orVar(
        vararg variables: BooleanVariable,
        name: String? = null,
    ): Pair<BooleanVariable, List<Constraint>> {
        val newVariable = boolVar(name = name)
        val constraints = variables.map { variable ->
            constraint { newVariable ge variable }
        }.toMutableList()
        constraints += constraint {
            newVariable le variables.sum()
        }
        return newVariable to constraints
    }

    /**
     * Creates a boolean variable representing the logical XOR of two variables.
     *
     * Example:
     * ```kotlin
     * val (xorVar, andVar, constraints) = xorVars(x1, x2)
     * // -> xorVar = x1 + x2 - 2*andVar
     * ```
     */
    public fun xorVars(
        first: BooleanVariable,
        second: BooleanVariable,
    ): Triple<BooleanVariable, BooleanVariable, List<Constraint>> {
        val (andVar, andConstraints) = andVar(first, second)
        val xorVar = boolVar()
        val xorConstraints = listOf(
            constraint { xorVar eq first + second - 2 * andVar }
        )
        return Triple(xorVar, andVar, (xorConstraints + andConstraints))
    }

    /**
     * Creates a variable that always equals the largest of [expressions].
     *
     * Only SCIP, the default solver, supports it.
     *
     * Example:
     * ```kotlin
     * val busiest = maxOf(mondayHours, tuesdayHours)
     * busiest le 1.2 * average
     * ```
     */
    public fun maxOf(vararg expressions: Expression): NumericVariable = maxOf(expressions.asIterable())

    /** Creates a variable that always equals the largest of [expressions]. Only SCIP supports it. */
    public fun maxOf(expressions: Iterable<Expression>): NumericVariable = define(ExactFunction.MAX, expressions)

    /** Creates a variable that always equals the smallest of [expressions]. Only SCIP supports it. */
    public fun minOf(vararg expressions: Expression): NumericVariable = minOf(expressions.asIterable())

    /** Creates a variable that always equals the smallest of [expressions]. Only SCIP supports it. */
    public fun minOf(expressions: Iterable<Expression>): NumericVariable = define(ExactFunction.MIN, expressions)

    /** Creates a variable that always equals the absolute value of [expression]. Only SCIP supports it. */
    public fun abs(expression: Expression): NumericVariable = define(ExactFunction.ABS, listOf(expression))

    private fun define(function: ExactFunction, expressions: Iterable<Expression>): NumericVariable {
        val operands = expressions.toList()
        require(operands.isNotEmpty()) { "At least one expression is needed" }
        val result = numVar()
        definitions += Definition(result, function, operands)
        return result
    }

    /**
     * Creates a variable that is at least the maximum among expressions.
     *
     * It only equals the maximum if the objective minimizes it. Otherwise it can be larger, without any warning.
     * [maxOf] is always exact, but needs SCIP.
     *
     * Example:
     * ```kotlin
     * val (maxVar, constraints) = maxVar(x1 + x2, x3)
     * // -> maxVar >= each expression
     * // minimize(maxVar)
     * ```
     */
    public fun maxVar(vararg expressions: Expression): Pair<Variable, List<Constraint>> {
        val newVariable = numVar()
        val constraints = expressions.map { expression ->
            constraint { newVariable ge expression }
        }
        return newVariable to constraints
    }

    /**
     * Creates a variable that is at most the minimum among expressions.
     *
     * It only equals the minimum if the objective maximizes it. Otherwise it can be smaller, without any warning.
     * [minOf] is always exact, but needs SCIP.
     *
     * Example:
     * ```kotlin
     * val (minVar, constraints) = minVar(x1 + x2, x3)
     * // -> minVar <= each expression
     * // maximize(minVar)
     * ```
     */
    public fun minVar(vararg expressions: Expression): Pair<Variable, List<Constraint>> {
        val newVariable = numVar()
        val constraints = expressions.map { expression ->
            constraint { newVariable le expression }
        }
        return newVariable to constraints
    }

    /**
     * Creates variables and constraint representing the absolute value of an expression.
     *
     * It only equals the absolute value if the objective minimizes the resulting expression, or maximizes its
     * negative. Otherwise it can be larger, without any warning. [abs] is always exact, but needs SCIP.
     *
     * Example:
     * ```kotlin
     * val (pair, constraint, absExpr) = absoluteVar(x1 - x2)
     * // -> absExpr = |x1 - x2|
     * // minimize(absExpr)
     * ```
     */
    public fun absoluteVar(expression: Expression): Triple<Pair<Variable, Variable>, Constraint, Expression> {
        val positiveDeviation = numVar(lowerBound = 0)
        val negativeDeviation = numVar(lowerBound = 0)
        val constraint = constraint {
            positiveDeviation - negativeDeviation eq expression
        }
        val expressionToMinimize = positiveDeviation + negativeDeviation
        return Triple(
            positiveDeviation to negativeDeviation,
            constraint,
            expressionToMinimize,
        )
    }

    // -------------------------------------------------------------------------
    // Boolean constraint operations
    // -------------------------------------------------------------------------

    /**
     * Defines a constraint `x = 1` forcing true value for the variable.
     */
    public fun BooleanVariable.requireTrue(): Constraint {
        val x = this
        val constraint = constraint {
            x eq 1
        }
        return constraint
    }

    /**
     * Defines a constraint `x = 0` forcing false value for the variable.
     */
    public fun BooleanVariable.requireFalse(): Constraint {
        val x = this
        val constraint = constraint {
            x eq 0
        }
        return constraint
    }

    // -------------------------------------------------------------------------
    // Constraint configuration
    // -------------------------------------------------------------------------

    /**
     * Creates and registers a constraint within the current model.
     *
     * Example:
     * ```kotlin
     * constraint { 3*x1 + 2*x2 le 10 }
     * ```
     *
     * @throws IllegalArgumentException if [block] creates more than one constraint.
     */
    public fun constraint(block: ConstraintBuilder.() -> Constraint): Constraint {
        val constraint = ConstraintBuilder().single(block)
        constraints += constraint
        return constraint
    }

    /**
     * DSL-style named constraint.
     *
     * Example:
     * ```kotlin
     * "capacity" {
     *     x1 + x2 le 100
     * }
     * ```
     *
     * @throws IllegalArgumentException if [block] creates more than one constraint.
     */
    public operator fun String.invoke(block: ConstraintBuilder.() -> Constraint): Constraint {
        val constraint = ConstraintBuilder(this).single(block)
        constraints += constraint
        return constraint
    }

    /**
     * Creates a constraint that may be violated, at a cost of [penalty] for each unit.
     *
     * The cost is added to a minimized objective and subtracted from a maximized one. Without an objective, only the
     * penalties are minimized.
     *
     * Example:
     * ```kotlin
     * val overtime = softly(penalty = 5) { hours le 40 }
     * min(cost)
     * solve()
     * println(overtime.violation) // hours above 40
     * ```
     */
    public fun softly(
        penalty: Number,
        name: String? = null,
        block: ConstraintBuilder.() -> Constraint,
    ): SoftConstraint {
        val cost = requirePenalty(penalty)
        val constraint = ConstraintBuilder(name).single(block)
        require(constraints.none { it === constraint }) { "'$constraint' is already required by the model" }
        return SoftConstraint(constraint, cost).also { softConstraints += it }
    }

    /** Creates a constraint between two linear or quadratic expressions. */
    public fun constraint(
        left: Polynomial,
        right: Polynomial,
        relationship: Relationship,
    ): Constraint {
        require(relationship != Relationship.WITHIN) { "Use 'within' to create a constraint with two bounds" }
        return add(left, relationship, right)
    }

    override fun add(
        left: Polynomial,
        relationship: Relationship,
        right: Polynomial,
        upperBound: Double?,
    ): Constraint {
        val constraint = Constraint(left = left, right = right, relationship = relationship, upperBound = upperBound)
        constraints += constraint
        return constraint
    }

    // -------------------------------------------------------------------------
    // Objective configuration
    // -------------------------------------------------------------------------

    /**
     * Maximizes the smallest value among given expressions (max-min problem).
     *
     * Example:
     * ```kotlin
     * val (obj, z, cons) = maxmin(x1, x2, x3)
     * // -> maximize z, where z <= x1, z <= x2, z <= x3
     * ```
     */
    public fun maxmin(vararg expressions: Expression): Triple<Objective, Variable, List<Constraint>> {
        val newVariable = numVar()
        val constraints = expressions.map { expression ->
            newVariable le expression
        }
        val objective = max {
            newVariable
        }
        return Triple(objective, newVariable, constraints)
    }

    /**
     * Minimizes the largest value among given expressions (min-max problem).
     *
     * Example:
     * ```kotlin
     * val (obj, z, cons) = minmax(x1, x2, x3)
     * // -> minimize z, where z >= x1, z >= x2, z >= x3
     * ```
     */
    public fun minmax(vararg expressions: Expression): Triple<Objective, Variable, List<Constraint>> {
        val newVariable = numVar()
        val constraints = expressions.map { expression ->
            newVariable ge expression
        }
        val objective = min {
            newVariable
        }
        return Triple(objective, newVariable, constraints)
    }

    /** Defines a custom objective directly via builder. */
    public fun objective(block: ObjectiveBuilder.() -> Objective): Objective {
        val builder = ObjectiveBuilder()
        val newObjective = builder.block()
        objective = newObjective
        return newObjective
    }

    /**
     * Creates an objective from an expression and a goal.
     *
     * Example:
     * ```kotlin
     * 3*x1 + 2*x2 to Goal.MIN
     * // -> minimize 3*x1 + 2*x2
     * ```
     */
    public infix fun Polynomial.to(goal: Goal): Objective {
        val newObjective = Objective(
            expression = this@to,
            goal = goal,
        )
        objective = newObjective
        return newObjective
    }

    /**
     * Sets a minimization objective.
     *
     * Example:
     * ```kotlin
     * min { 3*x1 + 2*x2 }
     * ```
     */
    public fun min(block: OptimizerExtensions.() -> Polynomial): Objective {
        val builder = ObjectiveBuilder()
        val expression = builder.block()
        val newObjective = expression to Goal.MIN
        objective = newObjective
        return newObjective
    }

    /**
     * Sets a minimization objective directly from an expression.
     *
     * Example:
     * ```kotlin
     * min(3*x1 + 2*x2)
     * // -> minimize 3*x1 + 2*x2
     * ```
     */
    public infix fun min(expression: Polynomial): Objective {
        val newObjective = Objective(
            expression = expression,
            goal = Goal.MIN,
        )
        objective = newObjective
        return newObjective
    }

    /**
     * Sets a maximization objective.
     *
     * Example:
     * ```kotlin
     * max { 5*x1 + 4*x2 }
     * ```
     */
    public fun max(block: OptimizerExtensions.() -> Polynomial): Objective {
        val builder = ObjectiveBuilder()
        val expression = builder.block()
        val newObjective = expression to Goal.MAX
        objective = newObjective
        return newObjective
    }

    /**
     * Sets a maximization objective directly from an expression.
     *
     * Example:
     * ```kotlin
     * max(x1 + x2)
     * // -> maximize x1 + x2
     * ```
     */
    public infix fun max(expression: Polynomial): Objective {
        val newObjective = Objective(
            expression = expression,
            goal = Goal.MAX,
        )
        objective = newObjective
        return newObjective
    }

    /**
     * Sets several goals, from the most to the least important. Replaces any earlier objective.
     *
     * The model is solved once for each goal, and each solve keeps the results of the goals before it. A later goal
     * can only worsen an earlier one by its `allowedLoss`, plus a rounding margin of about a millionth of its value.
     *
     * [timeLimit] covers all goals together. If it ends the search, the best solution so far is returned as `FEASIBLE`.
     * Penalties of [softly] belong to the first goal.
     *
     * Example:
     * ```kotlin
     * rankedGoals {
     *     min(cost, allowedLoss = 100)
     *     min(lateness)
     * }
     * println(solve().goalValues)
     * ```
     */
    public fun rankedGoals(block: RankedGoalsBuilder.() -> Unit) {
        val newGoals = RankedGoalsBuilder().apply(block).goals.toList()
        require(newGoals.isNotEmpty()) { "Ranked goals need at least one goal" }
        objective = null
        goals = newGoals
    }

    // -------------------------------------------------------------------------
    // Model building
    // -------------------------------------------------------------------------

    public override fun toString(): String {
        return buildString {
            appendLine("SolverConfigurationBuilder:")
            appendLine("  Solver Type: $solver")
            appendLine("  Tolerance: $tolerance")
            numThreads?.let {
                appendLine("  Num Threads: $it")
            }
            timeLimit?.let {
                appendLine("  Time Limit: $it")
            }
            relativeGap?.let {
                appendLine("  Relative Gap: $it")
            }
            objective?.let {
                appendLine("  Objective:")
                appendLine("    $it")
            }
            if (goals.isNotEmpty()) {
                appendLine("  Ranked goals:")
                for (goal in goals) appendLine("    $goal")
            }
            appendLine("  Variables:")
            for (variable in variables.values) {
                when (variable) {
                    is BooleanVariable -> appendLine("    $variable")
                    is BoundedVariable -> {
                        val lbFinite = variable.lowerBound != Double.NEGATIVE_INFINITY
                        val ubFinite = variable.upperBound != Double.POSITIVE_INFINITY
                        val bounds = when {
                            lbFinite && ubFinite ->
                                "${formatDouble(variable.lowerBound)} <= $variable <= ${formatDouble(variable.upperBound)}"

                            lbFinite -> "${formatDouble(variable.lowerBound)} <= $variable"
                            ubFinite -> "$variable <= ${formatDouble(variable.upperBound)}"
                            else -> variable.toString()
                        }
                        appendLine("    $bounds")
                    }
                }
            }
            appendLine("  Constraints:")
            for (constraint in constraints) {
                appendLine("    $constraint")
            }
            for (constraint in softConstraints) {
                appendLine("    $constraint")
            }
            for (definition in definitions) {
                appendLine("    $definition")
            }
        }
    }

    public fun print() {
        println(this.toString())
    }

    /**
     * Builds and validates the solver configuration.
     *
     * It needs at least one variable and a solver type.
     *
     * Example:
     * ```kotlin
     * val solverConfig = SolverConfigurationBuilder().apply {
     *     val x1 = numVar("x1", lowerBound = 0.0)
     *     val x2 = numVar("x2", lowerBound = 0.0)
     *
     *     constraint { 3*x1 + 2*x2 le 10 }
     *     constraint { x1 + x2 ge 4 }
     *
     *     max { 5*x1 + 3*x2 }
     * }.build()
     * ```
     *
     * @throws IllegalStateException for models with products of variables, `onlyIf`, [maxOf], [minOf] or [abs],
     * because `MPSolver` cannot hold them, and for several [rankedGoals]. Use [solve].
     */
    public fun build(): SolverConfiguration {
        check(goals.size <= 1) { "An MPSolver cannot hold several ranked goals. Call solve() instead." }
        forgetResults()
        val translation = translate()
        check(translation.scip.isEmpty) {
            "An MPSolver cannot hold products of variables, onlyIf, maxOf, minOf or abs. Call solve() instead."
        }
        bind(translation)
        return translation.config
    }

    private fun translate(
        constraints: List<Constraint> = this.constraints,
        softConstraints: List<SoftConstraint> = this.softConstraints,
        objective: Objective? = goals.firstOrNull()?.toObjective() ?: this.objective,
        goalLimits: List<Double> = emptyList(),
        hints: Map<VariableName, Double> = this.hints,
        timeLimit: Duration? = this.timeLimit,
    ): LinearTranslation = LinearTranslation(
        type = solver ?: throw IllegalStateException("Choose solver"),
        variables = variables.values.toList(),
        constraints = constraints.toList(),
        softConstraints = softConstraints.toList(),
        definitions = definitions.toList(),
        objective = objective,
        rankedGoals = goals,
        goalLimits = goalLimits,
        hints = hints,
        timeLimit = timeLimit,
        numThreads = numThreads,
    )

    private fun RankedGoal<Polynomial>.toObjective() = Objective(expression, goal)

    /** Makes the results in [translation] readable through the variables, constraints and objective. */
    private fun bind(translation: LinearTranslation) {
        solverInstance = translation.config.solver
        for ((variable, handle) in variables.values.zip(translation.config.variables)) variable.variable = handle
        val handles = translation.constraints + translation.softConstraints
        for ((constraint, handle) in (constraints + softConstraints.map { it.constraint }).zip(handles)) {
            constraint.constraint = handle
            constraint.hasDualValues = handle != null && !translation.config.solver.isMip
        }
        objective?.objective = translation.config.objective
    }

    /** Makes results unreadable. OR-Tools would return 0 for them, which looks like a real value. */
    private fun forgetResults() {
        status = null
        for (variable in variables.values) variable.variable = null
        for (constraint in constraints) constraint.constraint = null
        for (soft in softConstraints) {
            soft.constraint.constraint = null
            soft.result = null
        }
        objective?.objective = null
    }

    /**
     * Solves the optimization problem defined in this builder.
     *
     * The model can be changed and solved again. Variables then hold the latest values, while earlier [Solution]s keep
     * theirs. Without an objective, any solution that satisfies the constraints is returned.
     *
     * Example:
     * ```kotlin
     * val solution = SolverConfigurationBuilder().apply {
     *     val x1 = numVar("x1", lowerBound = 0.0)
     *     val x2 = numVar("x2", lowerBound = 0.0)
     *
     *     constraint { 3*x1 + 2*x2 le 10 }
     *     constraint { x1 + x2 ge 4 }
     *
     *     max { 5*x1 + 3*x2 }
     *
     *     solver = SolverType.GLOP_LINEAR_PROGRAMMING
     * }.solve()
     * ```
     */
    public fun solve(): Solution {
        forgetResults()
        if (goals.isNotEmpty()) return solveRanked()
        val translation = translate()
        return finish(translation, translation.solve(relativeGap, tolerance))
    }

    /** Optimizes one goal after another, keeping the results of earlier ones as limits. */
    private fun solveRanked(): Solution {
        val started = TimeSource.Monotonic.markNow()
        val limits = mutableListOf<Double>()
        var firstBound: Double? = null
        var best: LinearTranslation? = null

        for ((index, goal) in goals.withIndex()) {
            val left = timeLimit?.let { it - started.elapsedNow() }
            val previous = best
            if (previous != null && left != null && !left.isPositive()) {
                return finish(previous, MPSolver.ResultStatus.FEASIBLE, firstBound)
            }
            val translation = translate(
                objective = goal.toObjective(),
                goalLimits = limits,
                hints = previous?.values() ?: hints,
                timeLimit = left,
            )
            val status = translation.solve(relativeGap, tolerance)

            if (!status.hasSolution) {
                if (previous == null || status == MPSolver.ResultStatus.UNBOUNDED) return finish(translation, status)
                // The previous solution is allowed, so the model is feasible. Some solvers call unbounded models infeasible.
                val unbounded = status == MPSolver.ResultStatus.INFEASIBLE &&
                        translate(objective = null, goalLimits = limits, timeLimit = left)
                            .solve(relativeGap = null, tolerance).hasSolution
                if (unbounded) return finish(translation, MPSolver.ResultStatus.UNBOUNDED)
                return finish(previous, MPSolver.ResultStatus.FEASIBLE, firstBound)
            }

            if (index == 0) firstBound = translation.config.provenBound(status)
            val value = translation.goalValues()[index]
            if (status != MPSolver.ResultStatus.OPTIMAL) {
                val previousValue = previous?.goalValues()?.get(index)
                val isWorse = previousValue != null &&
                        (if (goal.goal == Goal.MIN) value > previousValue else value < previousValue)
                return finish(if (isWorse) previous else translation, MPSolver.ResultStatus.FEASIBLE, firstBound)
            }
            best = translation
            val loss = goal.allowedLoss + GOAL_MARGIN * maxOf(1.0, kotlin.math.abs(value))
            limits += if (goal.goal == Goal.MIN) value + loss else value - loss
        }
        return finish(checkNotNull(best), MPSolver.ResultStatus.OPTIMAL, firstBound)
    }

    private fun LinearTranslation.values(): Map<VariableName, Double> =
        variables.keys.zip(config.variables) { name, variable -> name to variable.solutionValue() }.toMap()

    private fun finish(
        translation: LinearTranslation,
        status: MPSolver.ResultStatus,
        firstGoalBound: Double? = null,
    ): Solution {
        if (goals.isNotEmpty() && status.hasSolution) {
            translation.config.goalValues = translation.goalValues()
            translation.config.firstGoalBound = firstGoalBound
        }
        if (status.hasSolution) {
            bind(translation)
            for ((soft, violation) in softConstraints.zip(translation.violations())) soft.result = violation
        }
        this.status = status
        return Solution(
            status = status,
            config = translation.config,
            builder = this,
        )
    }

    /**
     * Finds constraints that cannot hold together, to explain why there is no solution.
     *
     * Without any one of them, the others could be satisfied, unless [timeLimit] ends the search early. There can be
     * other conflicts as well. The result is empty if the model has a solution. Variable ranges are not listed, but
     * can be part of the conflict.
     *
     * The model is solved several times, without its objective. Results of the last [solve] stay readable.
     *
     * Example:
     * ```kotlin
     * if (!solve().hasSolution) explainInfeasibility().forEach { println(it) }
     * // budget: 3 trucks <= 10
     * // demand: trucks >= 4
     * ```
     *
     * @throws IllegalStateException if the variable ranges conflict without any constraint, or if [timeLimit] ends the
     * search before a conflict is found.
     */
    public fun explainInfeasibility(): List<Constraint> {
        val started = TimeSource.Monotonic.markNow()
        val all = constraints.toList()

        fun statusOf(part: List<Constraint>): MPSolver.ResultStatus {
            val left = timeLimit?.let { it - started.elapsedNow() }
            if (left != null && !left.isPositive()) return MPSolver.ResultStatus.NOT_SOLVED
            // Without an objective, no part can be unbounded, which some solvers report as infeasible.
            // Soft constraints can always be violated, so they are never part of a conflict.
            return translate(part, softConstraints = emptyList(), objective = null, timeLimit = left).solve(relativeGap = null, tolerance)
        }

        val status = statusOf(all)
        if (status.hasSolution) return emptyList()
        check(status == MPSolver.ResultStatus.INFEASIBLE) { "The search ended before a conflict was found: $status" }
        check(statusOf(emptyList()) != MPSolver.ResultStatus.INFEASIBLE) {
            "The variable ranges conflict without any constraint"
        }

        var smallest = all
        val conflict = findConflict(all) { part ->
            val infeasible = statusOf(part) == MPSolver.ResultStatus.INFEASIBLE
            if (infeasible && part.size < smallest.size) smallest = part
            infeasible
        }
        // After the time limit, a part found earlier can be smaller than the final one.
        return if (conflict.size <= smallest.size) conflict else smallest
    }
}

package io.github.bartlomiejkrawczyk.linearsolver.cp

import com.google.ortools.Loader
import com.google.ortools.sat.CpModel
import com.google.ortools.sat.CpSolver
import com.google.ortools.sat.CpSolverSolutionCallback
import com.google.ortools.sat.CpSolverStatus
import com.google.ortools.sat.DoubleLinearExpr
import com.google.ortools.sat.IntVar
import com.google.ortools.sat.SatParameters
import io.github.bartlomiejkrawczyk.linearsolver.OptimizerDslMarker
import io.github.bartlomiejkrawczyk.linearsolver.expression.Expression
import io.github.bartlomiejkrawczyk.linearsolver.expression.LinearExpression
import io.github.bartlomiejkrawczyk.linearsolver.expression.VariableName
import io.github.bartlomiejkrawczyk.linearsolver.model.OptimizerExtensions
import io.github.bartlomiejkrawczyk.linearsolver.objective.Goal
import io.github.bartlomiejkrawczyk.linearsolver.tensor.NamedTensor
import io.github.bartlomiejkrawczyk.linearsolver.tensor.buildTensor
import kotlin.time.Duration
import kotlin.time.DurationUnit
import com.google.ortools.sat.Constraint as NativeConstraint

/**
 * DSL receiver of [cpSolve] and [cpOptimize].
 *
 * Collects variables, constraints and an optional objective, and translates them to CP-SAT in [build].
 * Every constraint function registers its constraint immediately.
 */
@OptimizerDslMarker
public class CpModelBuilder internal constructor() : OptimizerExtensions {

    private val declared = linkedMapOf<VariableName, CpVariable>()
    private val registered = mutableListOf<CpConstraint>()
    private val hints = linkedMapOf<VariableName, Long>()
    private var objective: Pair<Goal, Expression>? = null
    private var settings: SatParameters.Builder.() -> Unit = {}
    private var listener: (CpSearchControl.(CpSolution) -> Unit)? = null
    private var blockName: String? = null
    private var sequence = 1

    /** Variables declared so far, including those created for derived values. */
    public val variables: List<CpVariable>
        get() = declared.values.toList()

    /** Constraints registered so far. */
    public val constraints: List<CpConstraint>
        get() = registered.toList()

    /** Longest time to search. Without a limit, the search runs until it is conclusive. */
    public var timeLimit: Duration? = null
        set(value) {
            require(value == null || value.isPositive()) { "Time limit must be positive, but was $value" }
            field = value
        }

    /** Number of parallel search threads. By default, CP-SAT uses all cores. */
    public var numThreads: Int? = null
        set(value) {
            require(value == null || value > 0) { "Number of threads must be positive, but was $value" }
            field = value
        }

    // -------------------------------------------------------------------------
    // Variables
    // -------------------------------------------------------------------------

    /** Creates an integer variable limited to [range]. */
    public fun intVar(name: String? = null, range: LongRange): CpIntVar {
        require(!range.isEmpty()) { "Range of variable ${name ?: "(unnamed)"} is empty: $range" }
        return declare(CpIntVar(variableName(name), range))
    }

    /** Creates an integer variable limited to [range]. */
    public fun intVar(name: String? = null, range: IntRange): CpIntVar = intVar(name, range.toLongRange())

    /** Creates a boolean variable. */
    public fun boolVar(name: String? = null): CpBoolVar = declare(CpBoolVar(variableName(name)))

    private fun variableName(name: String?) = VariableName(name ?: "_x${sequence++}")

    private fun <V : CpVariable> declare(variable: V): V {
        require(variable.name !in declared) { "Variable with name ${variable.name} already exists" }
        declared[variable.name] = variable
        return variable
    }

    /** Creates an integer variable for each key. */
    public fun <T> vectorIntVar(vectorKeys: List<T>, range: LongRange, namePrefix: String? = null): NamedTensor<T, CpIntVar> =
        vectorVar(vectorKeys, namePrefix) { intVar(it, range) }

    /** Creates an integer variable for each key. */
    public fun <T> vectorIntVar(vectorKeys: List<T>, range: IntRange, namePrefix: String? = null): NamedTensor<T, CpIntVar> =
        vectorIntVar(vectorKeys, range.toLongRange(), namePrefix)

    /** Creates a boolean variable for each key. */
    public fun <T> vectorBoolVar(vectorKeys: List<T>, namePrefix: String? = null): NamedTensor<T, CpBoolVar> =
        vectorVar(vectorKeys, namePrefix) { boolVar(it) }

    /** Creates an item, such as an interval, for each key. The [provider] receives its name. */
    public fun <T, V : Any> vectorVar(vectorKeys: List<T>, namePrefix: String? = null, provider: (String) -> V): NamedTensor<T, V> =
        tensorVar(listOf(vectorKeys), namePrefix, provider)

    /** Creates an integer variable for each combination of keys. */
    public fun <T> tensorIntVar(tensorKeys: List<List<T>>, range: LongRange, namePrefix: String? = null): NamedTensor<T, CpIntVar> =
        tensorVar(tensorKeys, namePrefix) { intVar(it, range) }

    /** Creates an integer variable for each combination of keys. */
    public fun <T> tensorIntVar(tensorKeys: List<List<T>>, range: IntRange, namePrefix: String? = null): NamedTensor<T, CpIntVar> =
        tensorIntVar(tensorKeys, range.toLongRange(), namePrefix)

    /**
     * Creates a boolean variable for each combination of keys.
     *
     * Example:
     * ```kotlin
     * val works = tensorBoolVar(listOf(people, shifts), namePrefix = "works")
     * for (shift in shifts) exactlyOne(people.map { works[it, shift] })
     * ```
     */
    public fun <T> tensorBoolVar(tensorKeys: List<List<T>>, namePrefix: String? = null): NamedTensor<T, CpBoolVar> =
        tensorVar(tensorKeys, namePrefix) { boolVar(it) }

    /** Creates an item, such as an interval, for each combination of keys. The [provider] receives its name. */
    public fun <T, V : Any> tensorVar(
        tensorKeys: List<List<T>>,
        namePrefix: String? = null,
        provider: (String) -> V,
    ): NamedTensor<T, V> = buildTensor(tensorKeys, namePrefix, provider)

    // -------------------------------------------------------------------------
    // Linear constraints
    // -------------------------------------------------------------------------

    public infix fun Expression.le(value: Number): CpLinearConstraint = this le constant(value)
    public infix fun Number.le(other: Expression): CpLinearConstraint = constant(this) le other
    public infix fun Expression.le(other: Expression): CpLinearConstraint =
        linear(this, "<=", other) { left, right -> model.addLessOrEqual(left, right) }

    public infix fun Expression.ge(value: Number): CpLinearConstraint = this ge constant(value)
    public infix fun Number.ge(other: Expression): CpLinearConstraint = constant(this) ge other
    public infix fun Expression.ge(other: Expression): CpLinearConstraint =
        linear(this, ">=", other) { left, right -> model.addGreaterOrEqual(left, right) }

    public infix fun Expression.eq(value: Number): CpLinearConstraint = this eq constant(value)
    public infix fun Number.eq(other: Expression): CpLinearConstraint = constant(this) eq other
    public infix fun Expression.eq(other: Expression): CpLinearConstraint =
        linear(this, "=", other) { left, right -> model.addEquality(left, right) }

    /** Requires both sides to differ. */
    public infix fun Expression.ne(value: Number): CpLinearConstraint = this ne constant(value)

    /** Requires both sides to differ. */
    public infix fun Number.ne(other: Expression): CpLinearConstraint = constant(this) ne other

    /** Requires both sides to differ. */
    public infix fun Expression.ne(other: Expression): CpLinearConstraint =
        linear(this, "!=", other) { left, right -> model.addDifferent(left, right) }

    private fun constant(value: Number): Expression = LinearExpression(constant = requireExact(value))

    private fun linear(
        left: Expression,
        symbol: String,
        right: Expression,
        add: CpTranslation.(com.google.ortools.sat.LinearExpr, com.google.ortools.sat.LinearExpr) -> NativeConstraint,
    ): CpLinearConstraint {
        requireWhole(left)
        requireWhole(right)
        val constraint = CpLinearConstraint(blockName, "$left $symbol $right") { add(linear(left), linear(right)) }
        registered += constraint
        return constraint
    }

    private fun register(description: String, translate: CpTranslation.() -> NativeConstraint): CpConstraint {
        val constraint = CpConstraint(blockName, description, translate)
        registered += constraint
        return constraint
    }

    /**
     * Names every constraint registered inside the block, and returns the block's result.
     *
     * Example:
     * ```kotlin
     * "opening hours" {
     *     task.start ge 8
     *     task.end le 16
     * }
     * ```
     */
    public operator fun <T> String.invoke(block: () -> T): T {
        val outer = blockName
        blockName = this
        try {
            return block()
        } finally {
            blockName = outer
        }
    }

    // -------------------------------------------------------------------------
    // Boolean constraints
    // -------------------------------------------------------------------------

    /** If this is true, [other] must be true as well. */
    public infix fun CpLiteral.implies(other: CpLiteral): CpConstraint =
        register("$this implies $other") { model.addImplication(literal(this@implies), literal(other)) }

    public fun exactlyOne(vararg literals: CpLiteral): CpConstraint = exactlyOne(literals.asIterable())
    public fun exactlyOne(literals: Iterable<CpLiteral>): CpConstraint = literals.toList().let { all ->
        register("exactly one of $all") { model.addExactlyOne(all.map { literal(it) }) }
    }

    public fun atMostOne(vararg literals: CpLiteral): CpConstraint = atMostOne(literals.asIterable())
    public fun atMostOne(literals: Iterable<CpLiteral>): CpConstraint = literals.toList().let { all ->
        register("at most one of $all") { model.addAtMostOne(all.map { literal(it) }) }
    }

    public fun atLeastOne(vararg literals: CpLiteral): CpConstraint = atLeastOne(literals.asIterable())
    public fun atLeastOne(literals: Iterable<CpLiteral>): CpConstraint = literals.toList().let { all ->
        register("at least one of $all") { model.addAtLeastOne(all.map { literal(it) }) }
    }

    // -------------------------------------------------------------------------
    // Derived values
    // -------------------------------------------------------------------------

    /** Requires all values to be pairwise different. */
    public fun allDifferent(vararg expressions: Expression): CpConstraint = allDifferent(expressions.asIterable())

    /** Requires all values to be pairwise different. */
    public fun allDifferent(expressions: Iterable<Expression>): CpConstraint {
        val terms = expressions.map { requireWhole(it) }.map { affine(it) }
        return register("all different $terms") { model.addAllDifferent(terms.map { linear(it) }) }
    }

    /** Returns a variable equal to the largest expression in every solution. */
    public fun maxOf(vararg expressions: Expression): CpIntVar = maxOf(expressions.asIterable())

    /** Returns a variable equal to the largest expression in every solution. */
    public fun maxOf(expressions: Iterable<Expression>): CpIntVar {
        val (operands, bounds) = operands("maxOf", expressions)
        val result = derived(bounds.maxOf { it.first }..bounds.maxOf { it.last })
        register("$result = max$operands") { model.addMaxEquality(linear(result), operands.map { linear(it) }) }
        return result
    }

    /** Returns a variable equal to the smallest expression in every solution. */
    public fun minOf(vararg expressions: Expression): CpIntVar = minOf(expressions.asIterable())

    /** Returns a variable equal to the smallest expression in every solution. */
    public fun minOf(expressions: Iterable<Expression>): CpIntVar {
        val (operands, bounds) = operands("minOf", expressions)
        val result = derived(bounds.minOf { it.first }..bounds.minOf { it.last })
        register("$result = min$operands") { model.addMinEquality(linear(result), operands.map { linear(it) }) }
        return result
    }

    /** Returns a variable equal to the absolute value of [expression] in every solution. */
    public fun abs(expression: Expression): CpIntVar = maxOf(expression, -expression)

    /** Returns a variable equal to the product of the expressions in every solution. */
    public fun product(vararg expressions: Expression): CpIntVar = product(expressions.asIterable())

    /** Returns a variable equal to the product of the expressions in every solution. */
    public fun product(expressions: Iterable<Expression>): CpIntVar {
        val (operands, _) = operands("product", expressions)
        if (operands.size == 1) return variableEqualTo(operands.single())
        return operands.drop(1).fold(operands.first()) { left, right -> productOfTwo(left, right) } as CpIntVar
    }

    private fun productOfTwo(first: Expression, second: Expression): CpIntVar {
        val a = bounds(first)
        val b = bounds(second)
        val corners = exactly("product of $first and $second") {
            listOf(a.first, a.last).flatMap { x -> listOf(b.first, b.last).map { y -> Math.multiplyExact(x, y) } }
        }
        val left = affine(first)
        val right = affine(second)
        val result = derived(corners.min()..corners.max())
        register("$result = ($left) * ($right)") {
            model.addMultiplicationEquality(linear(result), linear(left), linear(right))
        }
        return result
    }

    private fun operands(function: String, expressions: Iterable<Expression>): Pair<List<Expression>, List<LongRange>> {
        val operands = expressions.map { requireWhole(it) }
        require(operands.isNotEmpty()) { "$function needs at least one expression" }
        return operands to operands.map { bounds(it) }
    }

    private fun derived(range: LongRange): CpIntVar = intVar(range = range)

    private fun variableEqualTo(expression: Expression): CpIntVar =
        derived(bounds(expression)).also { it eq expression }

    /** Several CP-SAT constraints accept at most one variable per argument. */
    private fun affine(expression: Expression): Expression =
        if (expression.coefficients.count { it.value != 0.0 } <= 1) expression else variableEqualTo(expression)

    /** Smallest and largest value the expression can take, given the ranges of its variables. */
    private fun bounds(expression: Expression): LongRange = exactly("range of $expression") {
        var low = expression.constant.toLong()
        var high = low
        for ((name, coefficient) in expression.coefficients) {
            val range = declared[name]?.range
                ?: throw IllegalStateException("Variable $name is used but was never declared")
            val first = Math.multiplyExact(range.first, coefficient.toLong())
            val last = Math.multiplyExact(range.last, coefficient.toLong())
            low = Math.addExact(low, minOf(first, last))
            high = Math.addExact(high, maxOf(first, last))
        }
        low..high
    }

    private fun <T> exactly(description: String, compute: () -> T): T =
        try {
            compute()
        } catch (e: ArithmeticException) {
            throw IllegalArgumentException("The $description is too large. Use smaller variable ranges.", e)
        }

    // -------------------------------------------------------------------------
    // Scheduling
    // -------------------------------------------------------------------------

    /**
     * Creates an interval with a fixed duration.
     *
     * @param start Allowed starting positions. The interval may end after the last of them.
     */
    public fun interval(name: String? = null, start: LongRange, duration: Long): CpInterval {
        val parts = fixedParts(name, start, duration)
        return CpInterval(parts.name, parts.start, parts.duration, parts.end)
    }

    /** Creates an interval with a fixed duration. [start] holds its allowed starting positions. */
    public fun interval(name: String? = null, start: IntRange, duration: Int): CpInterval =
        interval(name, start.toLongRange(), duration.toLong())

    /** Creates an interval whose duration is chosen by the solver. [start] holds its allowed starting positions. */
    public fun interval(name: String? = null, start: LongRange, duration: LongRange): CpInterval {
        val parts = variableParts(name, start, duration)
        return CpInterval(parts.name, parts.start, parts.duration, parts.end)
    }

    /** Creates an interval whose duration is chosen by the solver. [start] holds its allowed starting positions. */
    public fun interval(name: String? = null, start: IntRange, duration: IntRange): CpInterval =
        interval(name, start.toLongRange(), duration.toLongRange())

    /**
     * Creates an interval that may be left out.
     *
     * @param start Allowed starting positions.
     * @param present Decides whether it takes place. A new variable is created by default.
     */
    public fun optionalInterval(
        name: String? = null,
        start: LongRange,
        duration: Long,
        present: CpLiteral? = null,
    ): CpOptionalInterval = optional(fixedParts(name, start, duration), present)

    /** Creates an interval with a fixed duration that may be left out. */
    public fun optionalInterval(
        name: String? = null,
        start: IntRange,
        duration: Int,
        present: CpLiteral? = null,
    ): CpOptionalInterval = optionalInterval(name, start.toLongRange(), duration.toLong(), present)

    /** Creates an interval that may be left out and whose duration is chosen by the solver. */
    public fun optionalInterval(
        name: String? = null,
        start: LongRange,
        duration: LongRange,
        present: CpLiteral? = null,
    ): CpOptionalInterval = optional(variableParts(name, start, duration), present)

    /** Creates an interval that may be left out and whose duration is chosen by the solver. */
    public fun optionalInterval(
        name: String? = null,
        start: IntRange,
        duration: IntRange,
        present: CpLiteral? = null,
    ): CpOptionalInterval = optionalInterval(name, start.toLongRange(), duration.toLongRange(), present)

    private class IntervalParts(val name: String, val start: CpIntVar, val duration: Expression, val end: Expression)

    private fun fixedParts(name: String?, start: LongRange, duration: Long): IntervalParts {
        require(duration >= 0) { "Duration must not be negative, but was $duration" }
        val size = constant(duration)
        val fullName = name ?: "_interval${sequence++}"
        val first = intVar("$fullName.start", start)
        return IntervalParts(fullName, first, size, first + size)
    }

    private fun variableParts(name: String?, start: LongRange, duration: LongRange): IntervalParts {
        require(duration.first >= 0) { "Duration must not be negative, but was $duration" }
        val fullName = name ?: "_interval${sequence++}"
        val first = intVar("$fullName.start", start)
        val size = intVar("$fullName.duration", duration)
        val sum = first + size
        // CP-SAT accepts only one variable per interval argument, so the end cannot be the sum itself.
        val end = intVar("$fullName.end", bounds(sum))
        end eq sum
        return IntervalParts(fullName, first, size, end)
    }

    private fun optional(parts: IntervalParts, present: CpLiteral?): CpOptionalInterval =
        CpOptionalInterval(
            name = parts.name,
            start = parts.start,
            duration = parts.duration,
            end = parts.end,
            present = present ?: boolVar("${parts.name}.present"),
        )

    /** Allows at most one of the intervals at any time. Absent intervals are ignored. */
    public fun noOverlap(vararg intervals: CpInterval): CpConstraint = noOverlap(intervals.asIterable())

    /** Allows at most one of the intervals at any time. Absent intervals are ignored. */
    public fun noOverlap(intervals: Iterable<CpInterval>): CpConstraint = intervals.toList().let { all ->
        register("no overlap of $all") { model.addNoOverlap(all.map { interval(it) }) }
    }

    /**
     * Limits the total demand of the intervals taking place at any time.
     *
     * Example:
     * ```kotlin
     * cumulative(capacity = 5, cut to 2, weld to 4) // cut and weld cannot run together
     * ```
     */
    public fun cumulative(capacity: Int, vararg demands: Pair<CpInterval, Int>): CpConstraint =
        cumulative(capacity, demands.toMap())

    /** Limits the total demand of the intervals taking place at any time. */
    public fun cumulative(capacity: Int, demands: Map<out CpInterval, Int>): CpConstraint {
        require(capacity >= 0) { "Capacity must not be negative, but was $capacity" }
        for ((interval, demand) in demands) {
            require(demand >= 0) { "Demand of $interval must not be negative, but was $demand" }
        }
        val all = demands.toMap()
        return register("capacity $capacity for $all") {
            model.addCumulative(capacity.toLong()).also { constraint ->
                for ((interval, demand) in all) constraint.addDemand(interval(interval), demand.toLong())
            }
        }
    }

    // -------------------------------------------------------------------------
    // Placement
    // -------------------------------------------------------------------------

    /**
     * Creates a rectangle.
     *
     * [x] and [y] hold the allowed positions of its lowest corner, not the container.
     * To keep it inside a container of width 20, add `rectangle.xEnd le 20`.
     */
    public fun rectangle(name: String? = null, x: LongRange, y: LongRange, width: Long, height: Long): CpRectangle {
        val fullName = name ?: "_rectangle${sequence++}"
        return CpRectangle(fullName, interval("$fullName.x", x, width), interval("$fullName.y", y, height))
    }

    /** Creates a rectangle. [x] and [y] hold the allowed positions of its lowest corner. */
    public fun rectangle(name: String? = null, x: IntRange, y: IntRange, width: Int, height: Int): CpRectangle =
        rectangle(name, x.toLongRange(), y.toLongRange(), width.toLong(), height.toLong())

    /**
     * Creates a rectangle that may be left out.
     *
     * @param present Decides whether it is placed. A new variable is created by default.
     */
    public fun optionalRectangle(
        name: String? = null,
        x: LongRange,
        y: LongRange,
        width: Long,
        height: Long,
        present: CpLiteral? = null,
    ): CpOptionalRectangle {
        val fullName = name ?: "_rectangle${sequence++}"
        val placed = present ?: boolVar("$fullName.present")
        return CpOptionalRectangle(
            name = fullName,
            horizontal = optionalInterval("$fullName.x", x, width, placed),
            vertical = optionalInterval("$fullName.y", y, height, placed),
            present = placed,
        )
    }

    /** Creates a rectangle that may be left out. [x] and [y] hold the allowed positions of its lowest corner. */
    public fun optionalRectangle(
        name: String? = null,
        x: IntRange,
        y: IntRange,
        width: Int,
        height: Int,
        present: CpLiteral? = null,
    ): CpOptionalRectangle =
        optionalRectangle(name, x.toLongRange(), y.toLongRange(), width.toLong(), height.toLong(), present)

    /** Prevents the rectangles from covering each other. Absent rectangles are ignored. */
    public fun noOverlap2D(vararg rectangles: CpRectangle): CpConstraint = noOverlap2D(rectangles.asIterable())

    /** Prevents the rectangles from covering each other. Absent rectangles are ignored. */
    public fun noOverlap2D(rectangles: Iterable<CpRectangle>): CpConstraint = rectangles.toList().let { all ->
        register("no 2D overlap of $all") {
            model.addNoOverlap2D().also { constraint ->
                for (rectangle in all) {
                    constraint.addRectangle(interval(rectangle.horizontal), interval(rectangle.vertical))
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Objective and search
    // -------------------------------------------------------------------------

    /** Minimizes [expression], replacing any earlier objective. Fractions are allowed. */
    public fun min(expression: Expression) {
        setObjective(Goal.MIN, expression)
    }

    /** Maximizes [expression], replacing any earlier objective. Fractions are allowed. */
    public fun max(expression: Expression) {
        setObjective(Goal.MAX, expression)
    }

    private fun setObjective(goal: Goal, expression: Expression) {
        require((expression.coefficients.values + expression.constant).all { it.isFinite() }) {
            "Objective must contain only finite numbers: $expression"
        }
        objective = goal to expression
    }

    /** Suggests a starting value, which can speed up the search. The last hint for a variable wins. */
    public infix fun CpIntVar.hint(value: Long) {
        hints[name] = value
    }

    /** Suggests a starting value, which can speed up the search. The last hint for a variable wins. */
    public infix fun CpIntVar.hint(value: Int) {
        hints[name] = value.toLong()
    }

    /** Suggests a starting value, which can speed up the search. The last hint for a variable wins. */
    public infix fun CpBoolVar.hint(value: Boolean) {
        hints[name] = if (value) 1L else 0L
    }

    /** Sets any other CP-SAT parameter. Applied after [timeLimit] and [numThreads]. */
    public fun parameters(block: SatParameters.Builder.() -> Unit) {
        settings = block
    }

    /**
     * Calls [listener] with each improved solution during the search.
     *
     * An exception thrown by the listener ends the search and is rethrown from [solve].
     *
     * Example:
     * ```kotlin
     * onSolution { solution ->
     *     println(solution.objectiveValue)
     *     if (solution.objectiveValue <= goodEnough) stop()
     * }
     * ```
     */
    public fun onSolution(listener: CpSearchControl.(CpSolution) -> Unit) {
        this.listener = listener
    }

    /** Translates the model to CP-SAT without solving it. */
    public fun build(): CpModel = translate().model

    private fun translate(): CpTranslation {
        Loader.loadNativeLibraries()
        val model = CpModel()
        val translation = CpTranslation(model, declared.mapValues { (name, variable) ->
            when (variable) {
                is CpIntVar -> model.newIntVar(variable.range.first, variable.range.last, name.value)
                is CpBoolVar -> model.newBoolVar(name.value)
            }
        })
        for (constraint in registered) constraint.addTo(translation)
        for ((name, value) in hints) model.addHint(translation.variable(name), value)
        objective?.let { (goal, expression) -> translation.addObjective(goal, expression) }
        return translation
    }

    private fun CpTranslation.addObjective(goal: Goal, expression: Expression) {
        val terms = expression.coefficients.filterValues { it != 0.0 }
        if ((terms.values + expression.constant).all { isWhole(it) }) {
            val whole = linear(expression)
            if (goal == Goal.MIN) model.minimize(whole) else model.maximize(whole)
        } else {
            val fractional = DoubleLinearExpr(
                terms.keys.map { variable(it) }.toTypedArray<IntVar>(),
                terms.values.toDoubleArray(),
                expression.constant,
            )
            if (goal == Goal.MIN) model.minimize(fractional) else model.maximize(fractional)
        }
    }

    /**
     * Solves the model. It can be changed and solved again; variables then hold the latest values.
     *
     * Infeasible models and expired time limits are reported through [CpSolution.status].
     *
     * @throws IllegalStateException if the model is invalid.
     */
    public fun solve(): CpSolution {
        for (variable in declared.values) variable.solution = null

        val translation = translate()
        val solver = CpSolver()
        timeLimit?.let { solver.parameters.maxTimeInSeconds = it.toDouble(DurationUnit.SECONDS) }
        numThreads?.let { solver.parameters.numWorkers = it }
        solver.parameters.settings()

        val callback = listener?.let { ListenerCallback(it, translation) }
        val status = if (callback == null) solver.solve(translation.model) else solver.solve(translation.model, callback)
        callback?.failure?.let { throw it }

        if (status == CpSolverStatus.MODEL_INVALID) {
            throw IllegalStateException("The model is invalid: ${translation.model.validate()} ${solver.solutionInfo()}".trim())
        }
        if (status != CpSolverStatus.OPTIMAL && status != CpSolverStatus.FEASIBLE) {
            return CpSolution(status, values = null, objective = null, bound = null)
        }

        val values = translation.variables.mapValues { (_, variable) -> solver.value(variable) }
        for ((name, variable) in declared) variable.solution = values[name]
        return CpSolution(
            status = status,
            values = values,
            objective = objective?.let { solver.objectiveValue() },
            bound = objective?.let { solver.bestObjectiveBound() },
        )
    }

    private inner class ListenerCallback(
        private val listener: CpSearchControl.(CpSolution) -> Unit,
        private val translation: CpTranslation,
    ) : CpSolverSolutionCallback() {

        var failure: Throwable? = null

        // Called from native code, which exceptions must never reach.
        @Suppress("TooGenericExceptionCaught")
        override fun onSolutionCallback() {
            if (failure != null) return
            try {
                val solution = CpSolution(
                    status = CpSolverStatus.FEASIBLE,
                    values = translation.variables.mapValues { (_, variable) -> value(variable) },
                    objective = objective?.let { objectiveValue() },
                    bound = objective?.let { bestObjectiveBound() },
                )
                CpSearchControl { stopSearch() }.listener(solution)
            } catch (e: Throwable) {
                failure = e
                stopSearch()
            }
        }
    }

    override fun toString(): String = buildString {
        appendLine("CpModelBuilder:")
        objective?.let { (goal, expression) -> appendLine("  Objective: ${goal.name.lowercase()}: $expression") }
        appendLine("  Variables:")
        for (variable in declared.values) {
            when (variable) {
                is CpBoolVar -> appendLine("    (bool) $variable")
                is CpIntVar -> appendLine("    ${variable.range.first} <= $variable <= ${variable.range.last}")
            }
        }
        appendLine("  Constraints:")
        for (constraint in registered) appendLine("    $constraint")
    }

    public fun print() {
        println(this)
    }
}

private fun IntRange.toLongRange(): LongRange = first.toLong()..last.toLong()

package io.github.bartlomiejkrawczyk.linearsolver.cp

import com.google.ortools.Loader
import com.google.ortools.sat.CpModel
import com.google.ortools.sat.CpSolver
import com.google.ortools.sat.CpSolverSolutionCallback
import com.google.ortools.sat.CpSolverStatus
import com.google.ortools.sat.DoubleLinearExpr
import com.google.ortools.sat.DecisionStrategyProto.DomainReductionStrategy
import com.google.ortools.sat.DecisionStrategyProto.VariableSelectionStrategy
import com.google.ortools.sat.IntVar
import com.google.ortools.sat.LinearExpr
import com.google.ortools.sat.SatParameters
import com.google.ortools.util.Domain
import io.github.bartlomiejkrawczyk.linearsolver.OptimizerDslMarker
import io.github.bartlomiejkrawczyk.linearsolver.expression.Expression
import io.github.bartlomiejkrawczyk.linearsolver.expression.LinearExpression
import io.github.bartlomiejkrawczyk.linearsolver.expression.VariableName
import io.github.bartlomiejkrawczyk.linearsolver.expression.valueWith
import io.github.bartlomiejkrawczyk.linearsolver.model.OptimizerExtensions
import io.github.bartlomiejkrawczyk.linearsolver.constraint.requirePenalty
import io.github.bartlomiejkrawczyk.linearsolver.objective.Goal
import io.github.bartlomiejkrawczyk.linearsolver.objective.RankedGoal
import io.github.bartlomiejkrawczyk.linearsolver.tensor.NamedTensor
import io.github.bartlomiejkrawczyk.linearsolver.tensor.buildTensor
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.DurationUnit
import kotlin.time.TimeSource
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
    private var userGoals: List<RankedGoal<Expression>> = emptyList()
    private val softConstraints = mutableListOf<CpSoftConstraint>()

    /** The goals given by the user, with the penalties of soft constraints in the first. Empty without an objective. */
    private val goals: List<RankedGoal<Expression>>
        get() {
            if (softConstraints.isEmpty()) return userGoals
            val penalties = softConstraints.flatMap { soft -> soft.violations.map { it * soft.penalty } }.sum()
            val first = userGoals.firstOrNull() ?: return listOf(RankedGoal(Goal.MIN, penalties, allowedLoss = 0.0))
            val total = if (first.goal == Goal.MIN) first.expression + penalties else first.expression - penalties
            return listOf(RankedGoal(first.goal, total, first.allowedLoss)) + userGoals.drop(1)
        }
    private var settings: SatParameters.Builder.() -> Unit = {}
    private var listener: (CpSearchControl.(CpSolution) -> Unit)? = null
    private var logListener: ((String) -> Unit)? = null
    private val strategies = mutableListOf<CpTranslation.() -> Unit>()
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

    /**
     * Stops once the objective is proven to be within this fraction of the best possible value.
     *
     * For example, 0.05 accepts a solution at most 5% worse. Its status is still `OPTIMAL`.
     */
    public var relativeGap: Double? = null
        set(value) {
            require(value == null || value >= 0) { "Relative gap must not be negative, but was $value" }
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

    /**
     * Creates an integer variable limited to certain [values].
     *
     * Example:
     * ```kotlin
     * val batch = intVar("batch", values = listOf(10, 25, 50))
     * ```
     */
    public fun intVar(name: String? = null, values: Collection<Number>): CpIntVar {
        require(values.isNotEmpty()) { "Variable ${name ?: "(unnamed)"} needs at least one value" }
        val sorted = values.map { wholeNumber(it) }.distinct().sorted()
        return declare(CpIntVar(variableName(name), sorted.first()..sorted.last(), sorted))
    }

    /** Returns a fixed number as an expression, for functions that accept only expressions. */
    public fun constant(value: Number): Expression = LinearExpression(constant = requireExact(value))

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
        linear(this, "<=", other, { left, right -> left ge right + 1 }) { left, right -> model.addLessOrEqual(left, right) }

    public infix fun Expression.ge(value: Number): CpLinearConstraint = this ge constant(value)
    public infix fun Number.ge(other: Expression): CpLinearConstraint = constant(this) ge other
    public infix fun Expression.ge(other: Expression): CpLinearConstraint =
        linear(this, ">=", other, { left, right -> left le right - 1 }) { left, right -> model.addGreaterOrEqual(left, right) }

    public infix fun Expression.eq(value: Number): CpLinearConstraint = this eq constant(value)
    public infix fun Number.eq(other: Expression): CpLinearConstraint = constant(this) eq other
    public infix fun Expression.eq(other: Expression): CpLinearConstraint =
        linear(this, "=", other, { left, right -> left ne right }) { left, right -> model.addEquality(left, right) }

    /** Requires both sides to differ. */
    public infix fun Expression.ne(value: Number): CpLinearConstraint = this ne constant(value)

    /** Requires both sides to differ. */
    public infix fun Number.ne(other: Expression): CpLinearConstraint = constant(this) ne other

    /** Requires both sides to differ. */
    public infix fun Expression.ne(other: Expression): CpLinearConstraint =
        linear(this, "!=", other, { left, right -> left eq right }) { left, right -> model.addDifferent(left, right) }

    private fun linear(
        left: Expression,
        symbol: String,
        right: Expression,
        opposite: (Expression, Expression) -> CpLinearConstraint,
        add: CpTranslation.(LinearExpr, LinearExpr) -> NativeConstraint,
    ): CpLinearConstraint {
        requireWhole(left)
        requireWhole(right)
        val name = blockName
        val constraint = CpLinearConstraint(
            name = name,
            description = "$left $symbol $right",
            registerOpposite = { inBlock(name) { opposite(left, right) } },
        ) { add(linear(left), linear(right)) }
        constraint.limits = when (symbol) {
            "<=" -> CpLimits(left - right, Long.MIN_VALUE..0)
            ">=" -> CpLimits(left - right, 0..Long.MAX_VALUE)
            "=" -> CpLimits(left - right, 0L..0L)
            else -> null
        }
        registered += constraint
        return constraint
    }

    private fun register(
        description: String,
        isDefinition: Boolean = false,
        translate: CpTranslation.() -> NativeConstraint,
    ): CpConstraint {
        val constraint = CpConstraint(blockName, description, isDefinition, translate)
        registered += constraint
        return constraint
    }

    /** Computes a helper variable whose range already covers every result, so it restricts nothing. */
    private fun define(description: String, translate: CpTranslation.() -> NativeConstraint) {
        register(description, isDefinition = true, translate)
    }

    private fun defineEqual(variable: CpIntVar, expression: Expression, condition: CpLiteral? = null) {
        val constraint = register("$variable = $expression", isDefinition = true) {
            model.addEquality(linear(variable), linear(expression))
        }
        condition?.let { constraint onlyIf it }
    }

    /** Requires the value to lie in [range]. */
    public infix fun Expression.within(range: LongRange): CpConstraint {
        val expression = requireWhole(this)
        return register("$expression within $range") {
            model.addLinearConstraint(linear(expression), range.first, range.last)
        }.also { it.limits = CpLimits(expression, range) }
    }

    /** Requires the value to lie in [range]. */
    public infix fun Expression.within(range: IntRange): CpConstraint = this within range.toLongRange()

    /** Requires the value to be one of [values]. */
    public infix fun Expression.oneOf(values: Collection<Number>): CpConstraint {
        val expression = requireWhole(this)
        val allowed = values.map { wholeNumber(it) }.toLongArray()
        return register("$expression one of ${allowed.asList()}") {
            model.addLinearExpressionInDomain(linear(expression), Domain.fromValues(allowed))
        }
    }

    /**
     * Creates a constraint that may be violated, at a cost of [penalty] for each unit.
     *
     * The cost is added to a minimized objective and subtracted from a maximized one. Without an objective, only the
     * penalties are minimized. The block must create one constraint with `le`, `ge`, `eq` or `within`.
     *
     * Example:
     * ```kotlin
     * val late = softly(penalty = 5) { task.end le 12 }
     * min(cost)
     * solve()
     * println(late.violation) // time after 12
     * ```
     */
    public fun softly(penalty: Number, name: String? = null, block: () -> CpConstraint): CpSoftConstraint {
        val cost = requirePenalty(penalty)
        val variablesBefore = declared.keys.toSet()
        val constraintsBefore = registered.size
        try {
            val hard = inBlock(name ?: blockName, block)
            val created = registered.drop(constraintsBefore).filterNot { it.isDefinition }
            val limits = hard.limits
            require(created.singleOrNull() === hard && limits != null) {
                "A soft constraint needs a block with exactly one constraint, made with le, ge, eq or within, " +
                        "but it created: ${created.joinToString("; ")}"
            }
            return relax(hard, limits, cost).also { softConstraints += it }
        } catch (e: RuntimeException) {
            // Leaves no part of the rejected constraint behind.
            while (registered.size > constraintsBefore) registered.removeAt(registered.lastIndex)
            declared.keys.retainAll(variablesBefore)
            throw e
        }
    }

    /** Replaces [hard] with a constraint that variables for the violation can always satisfy. */
    private fun relax(hard: CpConstraint, limits: CpLimits, penalty: Double): CpSoftConstraint {
        val possible = bounds(limits.expression)
        val (above, below) = exactly("violation of $hard") {
            val above = if (limits.range.last == Long.MAX_VALUE) 0 else Math.subtractExact(possible.last, limits.range.last)
            val below = if (limits.range.first == Long.MIN_VALUE) 0 else Math.subtractExact(limits.range.first, possible.first)
            above to below
        }
        val tooMuch = above.takeIf { it > 0 }?.let { intVar("_violation${sequence++}.above", 0..it) }
        val tooLittle = below.takeIf { it > 0 }?.let { intVar("_violation${sequence++}.below", 0..it) }
        var expression = limits.expression
        if (tooMuch != null) expression -= tooMuch
        if (tooLittle != null) expression += tooLittle

        val relaxed = CpConstraint(hard.name, hard.description, isDefinition = true) {
            model.addLinearConstraint(linear(expression), limits.range.first, limits.range.last)
        }
        hard.copyConditionsTo(relaxed)
        registered[registered.indexOf(hard)] = relaxed
        return CpSoftConstraint(relaxed, penalty, tooMuch, tooLittle, limits)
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
    public operator fun <T> String.invoke(block: () -> T): T = inBlock(this, block)

    private fun <T> inBlock(name: String?, block: () -> T): T {
        val outer = blockName
        blockName = name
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

    /** Requires all literals to be true. */
    public fun allOf(vararg literals: CpLiteral): CpConstraint = allOf(literals.asIterable())

    /** Requires all literals to be true. */
    public fun allOf(literals: Iterable<CpLiteral>): CpConstraint = literals.toList().let { all ->
        register("all of $all") { model.addBoolAnd(all.map { literal(it) }) }
    }

    /** Requires all literals to be false. */
    public fun noneOf(vararg literals: CpLiteral): CpConstraint = noneOf(literals.asIterable())

    /** Requires all literals to be false. */
    public fun noneOf(literals: Iterable<CpLiteral>): CpConstraint = literals.toList().let { all ->
        register("none of $all") { model.addBoolAnd(all.map { literal(!it) }) }
    }

    /** Requires an odd number of literals to be true. For two literals, exactly one. */
    public fun xor(vararg literals: CpLiteral): CpConstraint = xor(literals.asIterable())

    /** Requires an odd number of literals to be true. For two literals, exactly one. */
    public fun xor(literals: Iterable<CpLiteral>): CpConstraint = literals.toList().let { all ->
        register("xor of $all") { model.addBoolXor(all.map { literal(it) }) }
    }

    // -------------------------------------------------------------------------
    // Combinations and sequences of values
    // -------------------------------------------------------------------------

    /**
     * Requires the values of [expressions], taken together, to match one of the [combinations].
     *
     * Example:
     * ```kotlin
     * allowedCombinations(listOf(size, color), listOf(listOf(1, 3), listOf(2, 5)))
     * ```
     */
    public fun allowedCombinations(expressions: List<Expression>, combinations: Collection<List<Number>>): CpConstraint {
        val terms = tableTerms(expressions, combinations)
        val rows = tableRows(combinations)
        return register("$terms in $combinations") {
            model.addAllowedAssignments(terms.map { linear(it) }).addTuples(rows)
        }
    }

    /** Requires the values of [expressions], taken together, to match none of the [combinations]. */
    public fun forbiddenCombinations(expressions: List<Expression>, combinations: Collection<List<Number>>): CpConstraint {
        val terms = tableTerms(expressions, combinations)
        val rows = tableRows(combinations)
        return register("$terms not in $combinations") {
            model.addForbiddenAssignments(terms.map { linear(it) }).addTuples(rows)
        }
    }

    private fun tableTerms(expressions: List<Expression>, combinations: Collection<List<Number>>): List<Expression> {
        require(expressions.isNotEmpty()) { "At least one expression is needed" }
        for (combination in combinations) {
            require(combination.size == expressions.size) {
                "Combination $combination must have ${expressions.size} values, one per expression"
            }
        }
        return affine(expressions)
    }

    private fun tableRows(combinations: Collection<List<Number>>): Array<LongArray> =
        combinations.map { row -> row.map { wholeNumber(it) }.toLongArray() }.toTypedArray()

    /**
     * Requires the [values], read in order, to follow the transitions from [start] to an [accepting] state.
     *
     * Example, at most two night shifts (1) in a row:
     * ```kotlin
     * automaton(nights, start = 0, accepting = setOf(0, 1, 2)) {
     *     for (state in 0..2) transition(state, 0, to = 0)
     *     transition(0, 1, to = 1)
     *     transition(1, 1, to = 2)
     * }
     * ```
     */
    public fun automaton(
        values: List<Expression>,
        start: Int,
        accepting: Set<Int>,
        block: CpAutomatonBuilder.() -> Unit,
    ): CpConstraint {
        val transitions = CpAutomatonBuilder().apply(block).transitions.toMap()
        if (values.isEmpty() || accepting.isEmpty() || transitions.isEmpty()) {
            val satisfied = values.isEmpty() && start in accepting
            return register("automaton over $values") {
                if (satisfied) model.addBoolAnd(emptyList()) else model.addBoolOr(emptyList())
            }
        }
        val terms = affine(values)
        return register("automaton over $terms") {
            val finals = accepting.map { it.toLong() }.toLongArray()
            model.addAutomaton(terms.map { linear(it) }, start.toLong(), finals).also { constraint ->
                for ((step, to) in transitions) constraint.addTransition(step.first, to, step.second)
            }
        }
    }

    /**
     * Requires the lists to be inverse: `first[i] == j` exactly when `second[j] == i`.
     *
     * For example, `first` is the position of each item, and `second` the item at each position.
     */
    public fun inverse(first: List<CpIntVar>, second: List<CpIntVar>): CpConstraint {
        require(first.size == second.size) { "Both lists need the same size, but have ${first.size} and ${second.size}" }
        return register("$first inverse of $second") {
            model.addInverse(
                first.map { variable(it.name) }.toTypedArray(),
                second.map { variable(it.name) }.toTypedArray(),
            )
        }
    }

    // -------------------------------------------------------------------------
    // Routes
    // -------------------------------------------------------------------------

    /**
     * Creates an arc between every two different nodes, in both directions.
     *
     * Example, a shortest round trip:
     * ```kotlin
     * val arcs = arcsBetween(cities)
     * circuit(arcs)
     * min(arcs.map { distance(it.from, it.to) * it.used }.sum())
     * ```
     */
    public fun <T> arcsBetween(nodes: Collection<T>, namePrefix: String = "arc"): List<CpArc<T>> =
        nodes.flatMap { from ->
            nodes.filter { it != from }.map { to -> CpArc(from, to, boolVar("${namePrefix}_${from}_$to")) }
        }

    /**
     * Requires the used arcs to form one round trip through all nodes.
     *
     * A node with a used arc to itself is skipped.
     */
    public fun <T> circuit(arcs: Collection<CpArc<T>>): CpConstraint {
        val all = arcs.toList()
        val nodes = nodeIndices(all)
        return register("circuit through ${nodes.keys}") {
            model.addCircuit().also { constraint ->
                for (arc in all) constraint.addArc(nodes.getValue(arc.from), nodes.getValue(arc.to), literal(arc.used))
            }
        }
    }

    /**
     * Requires the used arcs to form any number of round trips that start and end at [depot]
     * and together visit every other node once, as in vehicle routing.
     *
     * A node with a used arc to itself is skipped.
     */
    public fun <T> multipleCircuit(depot: T, arcs: Collection<CpArc<T>>): CpConstraint {
        val all = arcs.toList()
        require(all.any { it.from == depot || it.to == depot }) { "No arc starts or ends at depot $depot" }
        require(all.none { it.from == depot && it.to == depot }) { "Depot $depot cannot be skipped by an arc to itself" }
        val nodes = nodeIndices(all, depot)
        return register("round trips from $depot through ${nodes.keys - depot}") {
            model.addMultipleCircuit().also { constraint ->
                for (arc in all) constraint.addArc(nodes.getValue(arc.from), nodes.getValue(arc.to), literal(arc.used))
            }
        }
    }

    private fun <T> nodeIndices(arcs: List<CpArc<T>>, vararg first: T): Map<T, Int> =
        (first.toList() + arcs.flatMap { listOf(it.from, it.to) }).distinct().withIndex().associate { it.value to it.index }

    // -------------------------------------------------------------------------
    // Derived values
    // -------------------------------------------------------------------------

    /** Requires all values to be pairwise different. */
    public fun allDifferent(vararg expressions: Expression): CpConstraint = allDifferent(expressions.asIterable())

    /** Requires all values to be pairwise different. */
    public fun allDifferent(expressions: Iterable<Expression>): CpConstraint {
        val terms = affine(expressions)
        return register("all different $terms") { model.addAllDifferent(terms.map { linear(it) }) }
    }

    /** Returns a variable equal to the largest expression in every solution. */
    public fun maxOf(vararg expressions: Expression): CpIntVar = maxOf(expressions.asIterable())

    /** Returns a variable equal to the largest expression in every solution. */
    public fun maxOf(expressions: Iterable<Expression>): CpIntVar {
        val (operands, bounds) = operands("maxOf", expressions)
        val result = derived(bounds.maxOf { it.first }..bounds.maxOf { it.last })
        define("$result = max$operands") { model.addMaxEquality(linear(result), operands.map { linear(it) }) }
        return result
    }

    /** Returns a variable equal to the smallest expression in every solution. */
    public fun minOf(vararg expressions: Expression): CpIntVar = minOf(expressions.asIterable())

    /** Returns a variable equal to the smallest expression in every solution. */
    public fun minOf(expressions: Iterable<Expression>): CpIntVar {
        val (operands, bounds) = operands("minOf", expressions)
        val result = derived(bounds.minOf { it.first }..bounds.minOf { it.last })
        define("$result = min$operands") { model.addMinEquality(linear(result), operands.map { linear(it) }) }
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
        define("$result = ($left) * ($right)") {
            model.addMultiplicationEquality(linear(result), linear(left), linear(right))
        }
        return result
    }

    /**
     * Returns `dividend / divisor`, rounded toward zero as in Kotlin.
     *
     * The range of [divisor] must not contain 0.
     */
    public fun quotient(dividend: Expression, divisor: Expression): CpIntVar {
        val a = bounds(requireWhole(dividend))
        val b = bounds(requireWhole(divisor))
        require(0L !in b) { "Divisor $divisor can be 0: its range is $b" }
        val corners = listOf(a.first, a.last).flatMap { x -> listOf(b.first, b.last).map { y -> x / y } }
        val left = affine(dividend)
        val right = affine(divisor)
        val result = derived(corners.min()..corners.max())
        define("$result = ($left) / ($right)") {
            model.addDivisionEquality(linear(result), linear(left), linear(right))
        }
        return result
    }

    /** Returns `dividend / divisor`, rounded toward zero as in Kotlin. */
    public fun quotient(dividend: Expression, divisor: Number): CpIntVar = quotient(dividend, constant(divisor))

    /**
     * Returns `dividend % divisor`, with the sign of the dividend as in Kotlin.
     *
     * [divisor] must always be positive.
     */
    public fun remainder(dividend: Expression, divisor: Expression): CpIntVar {
        val a = bounds(requireWhole(dividend))
        val b = bounds(requireWhole(divisor))
        require(b.first > 0) { "Divisor $divisor must be positive: its range is $b" }
        val largest = b.last - 1
        val left = affine(dividend)
        val right = affine(divisor)
        val result = derived(minOf(0L, maxOf(a.first, -largest))..maxOf(0L, minOf(a.last, largest)))
        define("$result = ($left) % ($right)") {
            model.addModuloEquality(linear(result), linear(left), linear(right))
        }
        return result
    }

    /** Returns `dividend % divisor`, with the sign of the dividend as in Kotlin. */
    public fun remainder(dividend: Expression, divisor: Number): CpIntVar = remainder(dividend, constant(divisor))

    /**
     * Returns the item of [values] at a position chosen by the solver, and requires [index] to be valid.
     *
     * Example:
     * ```kotlin
     * val machine = intVar("machine", 0..2)
     * min(element(machine, listOf(30, 20, 45)))
     * ```
     */
    @JvmName("elementOfNumbers")
    public fun element(index: Expression, values: List<Number>): CpIntVar = element(index, values.map { constant(it) })

    /** Returns the item of [values] at a position chosen by the solver, and requires [index] to be valid. */
    public fun element(index: Expression, values: List<Expression>): CpIntVar {
        val (operands, bounds) = operands("element", values)
        val position = affine(requireWhole(index))
        val items = operands.map { affine(it) }
        val result = derived(bounds.minOf { it.first }..bounds.maxOf { it.last })
        register("$result = $items[$position]") {
            model.addElement(linear(position), items.map { linear(it) }, linear(result))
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
        derived(bounds(expression)).also { defineEqual(it, expression) }

    private fun affine(expressions: Iterable<Expression>): List<Expression> =
        expressions.map { requireWhole(it) }.map { affine(it) }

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
    public fun interval(name: String? = null, start: LongRange, duration: Long): CpInterval =
        CpInterval(fixedParts(name, start, duration))

    /** Creates an interval with a fixed duration. [start] holds its allowed starting positions. */
    public fun interval(name: String? = null, start: IntRange, duration: Int): CpInterval =
        interval(name, start.toLongRange(), duration.toLong())

    /** Creates an interval whose duration is chosen by the solver. [start] holds its allowed starting positions. */
    public fun interval(name: String? = null, start: LongRange, duration: LongRange): CpInterval =
        CpInterval(variableParts(name, start, duration))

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

    private fun fixedParts(name: String?, start: LongRange, duration: Long): IntervalParts {
        require(duration >= 0) { "Duration must not be negative, but was $duration" }
        val size = constant(duration)
        val fullName = name ?: "_interval${sequence++}"
        val first = intVar("$fullName.start", start)
        return IntervalParts(fullName, first, size, first + size, listOf(first))
    }

    private fun variableParts(name: String?, start: LongRange, duration: LongRange): IntervalParts {
        require(duration.first >= 0) { "Duration must not be negative, but was $duration" }
        val fullName = name ?: "_interval${sequence++}"
        return sizedParts(fullName, start, intVar("$fullName.duration", duration))
    }

    /** [size] is a duration depending on the single variable [sizeVariable]. */
    private fun sizedParts(name: String, start: LongRange, size: Expression, sizeVariable: CpVariable): IntervalParts {
        val first = intVar("$name.start", start)
        val sum = first + size
        // CP-SAT accepts only one variable per interval argument, so the end cannot be the sum itself.
        val end = intVar("$name.end", bounds(sum))
        defineEqual(end, sum)
        return IntervalParts(name, first, size, end, listOf(first, sizeVariable, end))
    }

    private fun sizedParts(name: String, start: LongRange, size: CpIntVar) = sizedParts(name, start, size, size)

    private fun optional(parts: IntervalParts, present: CpLiteral?): CpOptionalInterval =
        CpOptionalInterval(parts, present ?: boolVar("${parts.name}.present"))

    /**
     * Creates an interval that runs on exactly one of several options, each with its own duration.
     *
     * Example:
     * ```kotlin
     * val weld = flexibleInterval("weld", start = 0..100, durations = mapOf("robot" to 3, "manual" to 6))
     * noOverlap(cut["robot"], weld["robot"])
     * weld.start ge cut.end
     * // after solving: weld.selected
     * ```
     *
     * @param start Allowed starting positions.
     * @param durations Duration for each option.
     * @param present Decides whether the interval takes place at all. Always, if `null`.
     */
    public fun <T> flexibleInterval(
        name: String? = null,
        start: IntRange,
        durations: Map<T, Int>,
        present: CpLiteral? = null,
    ): CpFlexibleInterval<T> {
        require(durations.isNotEmpty()) { "At least one option is needed" }
        val lengths = durations.values.map { it.toLong() }
        val parts = variableParts(name, start.toLongRange(), lengths.min()..lengths.max())
        val options = durations.mapValues { (option, duration) ->
            val size = constant(duration)
            val chosen = boolVar("${parts.name}[$option].present")
            defineEqual(parts.duration as CpIntVar, size, condition = chosen)
            val end = parts.start + size
            CpOptionalInterval(IntervalParts("${parts.name}[$option]", parts.start, size, end, listOf(parts.start)), chosen)
        }
        val choices = options.values.map { it.present }
        define("one option of ${parts.name}") {
            val chosen = LinearExpr.newBuilder()
            for (choice in choices) chosen.add(literal(choice))
            if (present == null) model.addEquality(chosen, 1) else model.addEquality(chosen, literal(present))
        }
        return CpFlexibleInterval(parts, present, options)
    }

    /**
     * Prevents the interval from occupying any unit in [ranges], such as breaks or closing times.
     *
     * The interval cannot pause: it lies entirely before or after each range.
     *
     * Example:
     * ```kotlin
     * task.avoid(12..<13, 18..<32) // lunch and night
     * ```
     */
    public fun CpInterval.avoid(vararg ranges: IntRange): CpConstraint {
        val task = this
        val blocked = ranges.filterNot { it.isEmpty() }
        return register("$task avoids $blocked") {
            // Ranges may overlap each other, so they are merged first.
            model.addNoOverlap(merged(blocked).map { model.newFixedInterval(it.first, it.last - it.first + 1, "") } + interval(task))
        }
    }

    private fun merged(ranges: List<IntRange>): List<LongRange> {
        val result = mutableListOf<LongRange>()
        for (range in ranges.map { it.toLongRange() }.sortedBy { it.first }) {
            val last = result.lastOrNull()
            if (last != null && range.first <= last.last + 1) {
                result[result.lastIndex] = last.first..maxOf(last.last, range.last)
            } else {
                result += range
            }
        }
        return result
    }

    /**
     * Prevents overlaps and leaves [setupTime] between each interval and the one directly after it.
     *
     * Absent intervals are ignored. The result tells which interval follows which.
     *
     * Example:
     * ```kotlin
     * val line = sequence(jobs) { from, to -> if (color[from] == color[to]) 0 else 15 }
     * ```
     */
    public fun sequence(
        intervals: Collection<CpInterval>,
        setupTime: (from: CpInterval, to: CpInterval) -> Int = { _, _ -> 0 },
    ): CpSequence {
        val all = intervals.toList()
        require(all.distinct().size == all.size) { "Intervals of a sequence must be different" }
        val prefix = "_sequence${sequence++}"
        val successors = mutableMapOf<Pair<CpInterval, CpInterval>, CpBoolVar>()
        val first = all.associateWith { boolVar("$prefix.first.$it") }
        // The missing interval stands for both the beginning and the end.
        val arcs = mutableListOf<CpArc<CpInterval?>>()
        for (from in all) {
            arcs += CpArc(null, from, first.getValue(from))
            arcs += CpArc(from, null, boolVar("$prefix.last.$from"))
            from.presence?.let { arcs += CpArc(from, from, !it) }
            for (to in all) {
                if (from == to) continue
                val setup = setupTime(from, to)
                require(setup >= 0) { "Setup time from $from to $to must not be negative, but was $setup" }
                val follows = boolVar("$prefix.$from.$to")
                successors[from to to] = follows
                arcs += CpArc(from, to, follows)
                to.start ge from.end + setup onlyIf follows
            }
        }
        if (all.isNotEmpty() && all.all { it.presence != null }) {
            val empty = boolVar("$prefix.empty")
            arcs += CpArc(null, null, empty)
            for (interval in all) interval.presence?.let { empty implies !it }
        }
        if (all.isNotEmpty()) {
            circuit(arcs)
            // Already implied by the start constraints, but helps the solver.
            noOverlap(all)
        }
        return CpSequence(all, successors, first)
    }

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

    /**
     * Limits the total demand at any time, with a capacity and demands that the solver may choose.
     *
     * Use [constant] for the parts that are fixed.
     */
    public fun cumulative(capacity: Expression, demands: Map<out CpInterval, Expression>): CpConstraint {
        for ((interval, demand) in demands) {
            val range = bounds(requireWhole(demand))
            require(range.first >= 0) { "Demand of $interval must not be negative, but its range is $range" }
        }
        val limit = affine(requireWhole(capacity))
        val all = demands.mapValues { affine(it.value) }
        return register("capacity $limit for $all") {
            model.addCumulative(linear(limit)).also { constraint ->
                for ((interval, demand) in all) constraint.addDemand(interval(interval), linear(demand))
            }
        }
    }

    /**
     * Keeps a level, such as stock or a battery charge, within [levels] while [events] change it.
     *
     * Events at the same time are applied together.
     *
     * Example:
     * ```kotlin
     * reservoir(levels = 0..10, initial = 4, listOf(CpEvent(delivery, +6), CpEvent(shipment.start, -8)))
     * ```
     */
    public fun reservoir(levels: IntRange, initial: Int = 0, events: Collection<CpEvent>): CpConstraint {
        require(initial in levels) { "Initial level $initial must be within $levels" }
        val all = events.map { it.copy(time = affine(requireWhole(it.time))) }
        return register("level within $levels, starting at $initial, after $all") {
            val limits = levels.first.toLong() - initial to levels.last.toLong() - initial
            model.addReservoirConstraint(limits.first, limits.second).also { constraint ->
                for (event in all) {
                    val change = event.change.toLong()
                    if (event.active == null) constraint.addEvent(linear(event.time), change)
                    else constraint.addOptionalEvent(linear(event.time), change, literal(event.active))
                }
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
     *
     * @param rotatable Whether the solver may swap width and height.
     */
    public fun rectangle(
        name: String? = null,
        x: LongRange,
        y: LongRange,
        width: Long,
        height: Long,
        rotatable: Boolean = false,
    ): CpRectangle {
        val sides = sides(name, x, y, width, height, rotatable)
        return CpRectangle(sides.name, CpInterval(sides.horizontal), CpInterval(sides.vertical), sides.rotated)
    }

    /** Creates a rectangle. [x] and [y] hold the allowed positions of its lowest corner. */
    public fun rectangle(
        name: String? = null,
        x: IntRange,
        y: IntRange,
        width: Int,
        height: Int,
        rotatable: Boolean = false,
    ): CpRectangle = rectangle(name, x.toLongRange(), y.toLongRange(), width.toLong(), height.toLong(), rotatable)

    /**
     * Creates a rectangle that may be left out.
     *
     * @param present Decides whether it is placed. A new variable is created by default.
     * @param rotatable Whether the solver may swap width and height.
     */
    public fun optionalRectangle(
        name: String? = null,
        x: LongRange,
        y: LongRange,
        width: Long,
        height: Long,
        present: CpLiteral? = null,
        rotatable: Boolean = false,
    ): CpOptionalRectangle {
        val sides = sides(name, x, y, width, height, rotatable)
        val placed = present ?: boolVar("${sides.name}.present")
        return CpOptionalRectangle(
            name = sides.name,
            horizontal = CpOptionalInterval(sides.horizontal, placed),
            vertical = CpOptionalInterval(sides.vertical, placed),
            rotated = sides.rotated,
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
        rotatable: Boolean = false,
    ): CpOptionalRectangle = optionalRectangle(
        name, x.toLongRange(), y.toLongRange(), width.toLong(), height.toLong(), present, rotatable,
    )

    private class Sides(
        val name: String,
        val horizontal: IntervalParts,
        val vertical: IntervalParts,
        val rotated: CpBoolVar?,
    )

    private fun sides(
        name: String?,
        x: LongRange,
        y: LongRange,
        width: Long,
        height: Long,
        rotatable: Boolean,
    ): Sides {
        require(width >= 0 && height >= 0) { "Sizes must not be negative, but were $width and $height" }
        val fullName = name ?: "_rectangle${sequence++}"
        if (!rotatable || width == height) {
            return Sides(fullName, fixedParts("$fullName.x", x, width), fixedParts("$fullName.y", y, height), null)
        }
        val rotated = boolVar("$fullName.rotated")
        val turnedWidth = constant(width) + (height - width) * rotated
        val turnedHeight = constant(height) + (width - height) * rotated
        return Sides(
            name = fullName,
            horizontal = sizedParts("$fullName.x", x, turnedWidth, rotated),
            vertical = sizedParts("$fullName.y", y, turnedHeight, rotated),
            rotated = rotated,
        )
    }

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
        userGoals = listOf(RankedGoal(goal, requireFinite(expression), allowedLoss = 0.0))
    }

    /**
     * Sets several goals, from the most to the least important. Replaces any earlier objective.
     *
     * The model is solved once for each goal, and each solve keeps the results of the goals before it. A later goal
     * can only worsen an earlier one by its `allowedLoss`. All goals but the last need whole coefficients, and with
     * [softly] whole penalties as well, because penalties belong to the first goal.
     *
     * [timeLimit] covers all goals together. If it ends the search, the best solution so far is returned as `FEASIBLE`.
     * An [onSolution] listener is called for every goal, and stopping the search also skips the remaining goals.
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
    public fun rankedGoals(block: CpRankedGoalsBuilder.() -> Unit) {
        val newGoals = CpRankedGoalsBuilder().apply(block).goals.toList()
        require(newGoals.isNotEmpty()) { "Ranked goals need at least one goal" }
        newGoals.dropLast(1).forEach { requireWhole(it.expression) }
        userGoals = newGoals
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

    /** Calls [listener] with each line of the CP-SAT search log. */
    public fun onLog(listener: (String) -> Unit) {
        logListener = listener
    }

    /**
     * Tells the solver which variables to decide first, and which values to try first.
     *
     * Strategies are followed in the order they are added. They mostly matter with a single thread.
     */
    public fun decisionStrategy(
        expressions: List<Expression>,
        variableSelection: VariableSelectionStrategy = VariableSelectionStrategy.CHOOSE_FIRST,
        valueSelection: DomainReductionStrategy = DomainReductionStrategy.SELECT_MIN_VALUE,
    ) {
        val terms = affine(expressions)
        strategies += { model.addDecisionStrategy(terms.map { linear(it) }, variableSelection, valueSelection) }
    }

    /**
     * Translates the model to CP-SAT without solving it.
     *
     * @throws IllegalStateException for several [rankedGoals], because a `CpModel` holds only one. Use [solve].
     */
    public fun build(): CpModel {
        check(userGoals.size <= 1) { "A CpModel cannot hold several ranked goals. Call solve() instead." }
        return translate().model
    }

    private fun translate(
        goal: RankedGoal<Expression>? = goals.firstOrNull(),
        goalLimits: List<CpLimits> = emptyList(),
        hints: Map<VariableName, Long> = this.hints,
    ): CpTranslation {
        val translation = declareVariables()
        for (constraint in registered) constraint.addTo(translation)
        for ((name, value) in hints) translation.model.addHint(translation.variable(name), value)
        for (strategy in strategies) translation.strategy()
        for (limit in goalLimits) {
            translation.model.addLinearConstraint(translation.linear(limit.expression), limit.range.first, limit.range.last)
        }
        goal?.let { translation.addObjective(it.goal, it.expression) }
        return translation
    }

    private fun declareVariables(): CpTranslation {
        Loader.loadNativeLibraries()
        val model = CpModel()
        return CpTranslation(model, declared.mapValues { (name, variable) ->
            when (variable) {
                is CpBoolVar -> model.newBoolVar(name.value)
                is CpIntVar -> {
                    val values = variable.values
                    if (values == null) model.newIntVar(variable.range.first, variable.range.last, name.value)
                    else model.newIntVarFromDomain(Domain.fromValues(values.toLongArray()), name.value)
                }
            }
        })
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
        val started = TimeSource.Monotonic.markNow()
        val goals = goals
        // All but the last goal become constraints.
        goals.dropLast(1).forEach { requireWhole(it.expression) }
        val limits = mutableListOf<CpLimits>()
        var statistics = CpStatistics(Duration.ZERO, branches = 0, conflicts = 0)
        var values: Map<VariableName, Long>? = null
        var bound: Double? = null
        var finalStatus = CpSolverStatus.OPTIMAL

        // A model without goals is solved once as well.
        for (index in 0..maxOf(0, goals.lastIndex)) {
            val goal = goals.getOrNull(index)
            val left = timeLimit?.let { it - started.elapsedNow() }
            val previous = values
            if (previous != null && left != null && !left.isPositive()) {
                finalStatus = CpSolverStatus.FEASIBLE
                break
            }

            var stopped = false
            val stoppable = listener?.let { listener ->
                val wrapped: CpSearchControl.(CpSolution) -> Unit = { solution ->
                    CpSearchControl {
                        stopped = true
                        stop()
                    }.listener(solution)
                }
                wrapped
            }
            val translation = translate(goal, limits, hints + previous.orEmpty())
            val (solver, status) = search(translation, stoppable, left, goals, firstGoalBound = bound)
            statistics += solver.statistics()

            if (status != CpSolverStatus.OPTIMAL && status != CpSolverStatus.FEASIBLE) {
                if (previous == null) return CpSolution(status, values = null, goalValues = null, bound = null, statistics)
                finalStatus = CpSolverStatus.FEASIBLE
                break
            }

            val found = translation.values { solver.value(it) }
            if (goal != null && index == 0) bound = solver.bestObjectiveBound()
            if (status != CpSolverStatus.OPTIMAL) {
                finalStatus = CpSolverStatus.FEASIBLE
                if (previous == null || goal == null || !isWorse(goal, found, previous)) values = found
                break
            }
            values = found
            if (index < goals.lastIndex && goal != null) {
                if (stopped) {
                    finalStatus = CpSolverStatus.FEASIBLE
                    break
                }
                limits += limit(goal, found)
            }
        }

        val best = checkNotNull(values)
        for ((name, variable) in declared) variable.solution = best[name]
        return CpSolution(finalStatus, best, goals.map { it.valueIn(best) }, bound, statistics)
    }

    /** Keeps later goals from worsening [goal] by more than its allowed loss. */
    private fun limit(goal: RankedGoal<Expression>, values: Map<VariableName, Long>): CpLimits =
        exactly("limit of ${goal.expression}") {
            val value = goal.expression.wholeValue(values)
            val loss = goal.allowedLoss.toLong()
            val range = when (goal.goal) {
                Goal.MIN -> Long.MIN_VALUE..Math.addExact(value, loss)
                Goal.MAX -> Math.subtractExact(value, loss)..Long.MAX_VALUE
            }
            CpLimits(goal.expression, range)
        }

    private fun isWorse(goal: RankedGoal<Expression>, new: Map<VariableName, Long>, old: Map<VariableName, Long>): Boolean {
        val difference = goal.valueIn(new) - goal.valueIn(old)
        return if (goal.goal == Goal.MIN) difference > 0 else difference < 0
    }

    private fun RankedGoal<Expression>.valueIn(values: Map<VariableName, Long>): Double =
        expression.valueWith { values.getValue(it).toDouble() }

    /** Reads all variables, and lowers violations of soft constraints to their real size. */
    private fun CpTranslation.values(read: (IntVar) -> Long): Map<VariableName, Long> {
        val values = variables.mapValuesTo(linkedMapOf()) { (_, variable) -> read(variable) }
        for (soft in softConstraints) soft.tighten(values)
        return values
    }

    private fun CpSolver.statistics() = CpStatistics(wallTime().seconds, numBranches(), numConflicts())

    private fun search(
        translation: CpTranslation,
        listener: (CpSearchControl.(CpSolution) -> Unit)?,
        limit: Duration? = timeLimit,
        goals: List<RankedGoal<Expression>> = emptyList(),
        firstGoalBound: Double? = null,
        configure: SatParameters.Builder.() -> Unit = {},
    ): Pair<CpSolver, CpSolverStatus> {
        for (variable in declared.values) variable.solution = null

        val solver = CpSolver()
        limit?.let { solver.parameters.maxTimeInSeconds = it.toDouble(DurationUnit.SECONDS) }
        numThreads?.let { solver.parameters.numWorkers = it }
        relativeGap?.let { solver.parameters.relativeGapLimit = it }
        solver.parameters.settings()
        solver.parameters.configure()

        val guard = CallbackGuard { solver.stopSearch() }
        logListener?.let { log ->
            solver.parameters.logSearchProgress = true
            solver.parameters.logToStdout = false
            solver.setLogCallback { line -> guard.run { log(line) } }
        }
        // CpSolver.setBestBoundCallback is not offered: in OR-Tools 9.15 it crashes the JVM.

        val status =
            if (listener == null) solver.solve(translation.model)
            else solver.solve(translation.model, ListenerCallback(listener, translation, guard, goals, firstGoalBound))
        guard.failure?.let { throw it }

        check(status != CpSolverStatus.MODEL_INVALID) {
            "The model is invalid: ${translation.model.validate()} ${solver.solutionInfo()}".trim()
        }
        return solver to status
    }

    /** Runs code called from native threads, which exceptions must never reach. */
    private class CallbackGuard(private val stopSearch: () -> Unit) {

        @Volatile
        var failure: Throwable? = null
            private set

        @Synchronized
        fun run(block: () -> Unit) {
            if (failure != null) return
            try {
                block()
            } catch (e: Throwable) {
                failure = e
                stopSearch()
            }
        }
    }

    private inner class ListenerCallback(
        private val listener: CpSearchControl.(CpSolution) -> Unit,
        private val translation: CpTranslation,
        private val guard: CallbackGuard,
        private val goals: List<RankedGoal<Expression>>,
        private val firstGoalBound: Double?,
    ) : CpSolverSolutionCallback() {

        override fun onSolutionCallback() {
            guard.run {
                val values = translation.values { value(it) }
                val solution = CpSolution(
                    status = CpSolverStatus.FEASIBLE,
                    values = values,
                    goalValues = goals.map { it.valueIn(values) },
                    bound = if (goals.isEmpty()) null else firstGoalBound ?: bestObjectiveBound(),
                )
                CpSearchControl { stopSearch() }.listener(solution)
            }
        }
    }

    /**
     * Finds every solution of a model without an objective, using a single thread.
     *
     * Solutions differ in at least one variable, including the positions of absent optional items.
     *
     * @param limit Stops after this many solutions. Without it, the list can become very large.
     */
    public fun allSolutions(limit: Int? = null): CpSolutionSet {
        check(goals.isEmpty()) { "Finding all solutions requires a model without an objective or soft constraints" }
        require(limit == null || limit > 0) { "Limit must be positive, but was $limit" }
        val solutions = mutableListOf<CpSolution>()
        val userListener = listener
        val collect: CpSearchControl.(CpSolution) -> Unit = { solution ->
            // Stopping is not immediate, so more solutions may arrive.
            if (limit == null || solutions.size < limit) {
                solutions += solution
                userListener?.invoke(this, solution)
            }
            if (solutions.size == limit) stop()
        }
        val (_, status) = search(translate(), collect) {
            enumerateAllSolutions = true
            numWorkers = 1
        }
        return CpSolutionSet(
            solutions = solutions,
            complete = status == CpSolverStatus.OPTIMAL || status == CpSolverStatus.INFEASIBLE,
        )
    }

    /**
     * Finds constraints that cannot hold together, to explain why there is no solution.
     *
     * Without any one of them, the others could be satisfied, unless [timeLimit] ends the reduction early.
     * There can be other conflicts as well. The result is empty if the model has a solution.
     * Variable ranges are not listed, but can be part of the conflict.
     *
     * Example:
     * ```kotlin
     * if (!solve().hasSolution) explainInfeasibility().forEach { println(it) }
     * // opening hours: paint.end <= 16
     * // paint.start >= 14
     * ```
     *
     * @throws IllegalStateException if [timeLimit] ends the search before a conflict is found.
     */
    public fun explainInfeasibility(): List<CpConstraint> {
        val started = TimeSource.Monotonic.markNow()
        fun remaining(): Duration? = timeLimit?.let { it - started.elapsedNow() }

        val (status, found) = findConflict(registered.filterNot { it.isDefinition }, remaining())
        check(status != CpSolverStatus.UNKNOWN) { "The time limit ended the search before a conflict was found" }
        var conflict = found
        for (constraint in found) {
            if (constraint !in conflict) continue
            val left = remaining()
            if (left != null && !left.isPositive()) break
            val (reducedStatus, reduced) = findConflict(conflict - constraint, left)
            if (reducedStatus == CpSolverStatus.INFEASIBLE) conflict = reduced
        }
        return conflict
    }

    /** Solves with a switch on each candidate, and asks CP-SAT which switches cannot all be on. */
    private fun findConflict(candidates: List<CpConstraint>, limit: Duration?): Pair<CpSolverStatus, List<CpConstraint>> {
        val translation = declareVariables()
        for (constraint in registered) if (constraint.isDefinition) constraint.addTo(translation)
        val switches = candidates.associateBy { constraint ->
            val switch = translation.model.newBoolVar("")
            constraint.addTo(translation, guard = switch)
            translation.model.addAssumption(switch)
            switch.index
        }
        val (solver, status) = search(translation, listener = null, limit = limit)
        if (status != CpSolverStatus.INFEASIBLE) return status to emptyList()
        val indices = solver.sufficientAssumptionsForInfeasibility().toSet()
        return status to switches.filterKeys { it in indices }.values.toList()
    }

    override fun toString(): String = buildString {
        appendLine("CpModelBuilder:")
        if (userGoals.size == 1) appendLine("  Objective: ${userGoals.single()}")
        if (userGoals.size > 1) {
            appendLine("  Ranked goals:")
            for (goal in userGoals) appendLine("    $goal")
        }
        appendLine("  Variables:")
        for (variable in declared.values) {
            when (variable) {
                is CpBoolVar -> appendLine("    (bool) $variable")
                is CpIntVar -> appendLine(
                    variable.values?.let { "    $variable in $it" }
                        ?: "    ${variable.range.first} <= $variable <= ${variable.range.last}"
                )
            }
        }
        appendLine("  Constraints:")
        for (constraint in registered) {
            appendLine("    ${softConstraints.find { it.relaxed === constraint } ?: constraint}")
        }
    }

    public fun print() {
        println(this)
    }
}

private fun IntRange.toLongRange(): LongRange = first.toLong()..last.toLong()

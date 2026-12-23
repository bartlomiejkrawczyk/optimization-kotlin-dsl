package io.github.bartlomiejkrawczyk.linearsolver.cp

import com.google.ortools.sat.CpSolverStatus
import io.github.bartlomiejkrawczyk.linearsolver.expression.Expression
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory
import kotlin.math.absoluteValue

/** Fixes every assignment of small domains and compares feasibility with the plain Kotlin rule. */
class CpConstraintsTest {

    private val domain = -2L..2L

    private fun assignments(size: Int, values: Iterable<Long>): List<List<Long>> =
        (1..size).fold(listOf(emptyList())) { acc, _ -> acc.flatMap { prefix -> values.map { prefix + it } } }

    private fun ints(
        name: String,
        size: Int,
        expected: (List<Long>) -> Boolean,
        rule: CpModelBuilder.(List<CpIntVar>) -> Unit,
    ): DynamicTest = dynamicTest(name) {
        for (values in assignments(size, domain)) {
            val status = cpSolve {
                numThreads = 1
                rule(values.mapIndexed { i, value -> intVar("v$i", value..value) })
            }.status
            assertEquals(if (expected(values)) CpSolverStatus.OPTIMAL else CpSolverStatus.INFEASIBLE, status, "$name for $values")
        }
    }

    private fun bools(
        name: String,
        size: Int,
        expected: (List<Boolean>) -> Boolean,
        rule: CpModelBuilder.(List<CpBoolVar>) -> Unit,
    ): DynamicTest = dynamicTest(name) {
        for (values in assignments(size, 0L..1L)) {
            val status = cpSolve {
                numThreads = 1
                val variables = values.indices.map { boolVar("b$it") }
                variables.zip(values).forEach { (variable, value) -> variable eq value }
                rule(variables)
            }.status
            val feasible = expected(values.map { it == 1L })
            assertEquals(if (feasible) CpSolverStatus.OPTIMAL else CpSolverStatus.INFEASIBLE, status, "$name for $values")
        }
    }

    @TestFactory
    fun relations(): List<DynamicTest> = listOf(
        ints("a <= b", 2, { (a, b) -> a <= b }) { (a, b) -> a le b },
        ints("a >= b", 2, { (a, b) -> a >= b }) { (a, b) -> a ge b },
        ints("a = b", 2, { (a, b) -> a == b }) { (a, b) -> a eq b },
        ints("a != b", 2, { (a, b) -> a != b }) { (a, b) -> a ne b },
        ints("a <= 1", 1, { (a) -> a <= 1 }) { (a) -> a le 1 },
        ints("a >= 1", 1, { (a) -> a >= 1 }) { (a) -> a ge 1 },
        ints("a = 1", 1, { (a) -> a == 1L }) { (a) -> a eq 1 },
        ints("a != 1", 1, { (a) -> a != 1L }) { (a) -> a ne 1 },
        ints("1 <= a", 1, { (a) -> 1 <= a }) { (a) -> 1 le a },
        ints("1 >= a", 1, { (a) -> 1 >= a }) { (a) -> 1 ge a },
        ints("1 = a", 1, { (a) -> 1L == a }) { (a) -> 1 eq a },
        ints("1 != a", 1, { (a) -> 1L != a }) { (a) -> 1 ne a },
        ints("2a - 3b + 1 <= a + 2", 2, { (a, b) -> 2 * a - 3 * b + 1 <= a + 2 }) { (a, b) -> 2 * a - 3 * b + 1 le a + 2 },
    )

    @TestFactory
    fun booleans(): List<DynamicTest> = listOf(
        bools("a implies b", 2, { (a, b) -> !a || b }) { (a, b) -> a implies b },
        bools("!a implies b", 2, { (a, b) -> a || b }) { (a, b) -> !a implies b },
        bools("exactlyOne", 3, { v -> v.count { it } == 1 }) { exactlyOne(it) },
        bools("exactlyOne vararg", 2, { v -> v.count { it } == 1 }) { (a, b) -> exactlyOne(a, b) },
        bools("atMostOne", 3, { v -> v.count { it } <= 1 }) { atMostOne(it) },
        bools("atMostOne vararg", 2, { v -> v.count { it } <= 1 }) { (a, b) -> atMostOne(a, b) },
        bools("atLeastOne", 3, { v -> v.any { it } }) { atLeastOne(it) },
        bools("atLeastOne with negation", 2, { (a, b) -> a || !b }) { (a, b) -> atLeastOne(a, !b) },
        bools("negation in arithmetic", 2, { (a, b) -> !a && b }) { (a, b) -> !a + b eq 2 },
        bools("double negation", 1, { (a) -> a }) { (a) -> !!a eq 1 },
        bools("onlyIf", 2, { (a, b) -> !a || b }) { (a, b) -> b eq 1 onlyIf a },
        bools("onlyIf negation", 2, { (a, b) -> a || b }) { (a, b) -> b eq 1 onlyIf !a },
        bools("ne onlyIf", 2, { (a, b) -> !a || b }) { (a, b) -> b ne 0 onlyIf a },
        bools("onlyIf several", 3, { (a, b, c) -> !(a && b) || c }) { (a, b, c) -> (c eq 1).onlyIf(a, b) },
        bools("onlyIf chained", 3, { (a, b, c) -> !(a && b) || c }) { (a, b, c) -> c eq 1 onlyIf a onlyIf b },
    )

    @TestFactory
    fun `derived values`(): List<DynamicTest> = listOf(
        ints("allDifferent", 3, { it.toSet().size == 3 }) { allDifferent(it) },
        ints("allDifferent of expressions", 3, { (a, b, c) -> a + b != 2 * c }) { (a, b, c) -> allDifferent(a + b, 2 * c) },
        tight("maxOf", 3, { it.max() }) { maxOf(it) },
        tight("maxOf vararg", 2, { (a, b) -> maxOf(a + 1, 2 * b) }) { (a, b) -> maxOf(a + 1, 2 * b) },
        tight("minOf", 3, { it.min() }) { minOf(it) },
        tight("minOf vararg", 2, { (a, b) -> minOf(a + b, 1) }) { (a, b) -> minOf(a + b, 0 * a + 1) },
        tight("abs", 1, { (a) -> a.absoluteValue }) { (a) -> abs(a) },
        tight("abs of expression", 2, { (a, b) -> (a - 2 * b).absoluteValue }) { (a, b) -> abs(a - 2 * b) },
        tight("product", 2, { (a, b) -> a * b }) { (a, b) -> product(a, b) },
        tight("square", 1, { (a) -> a * a }) { (a) -> product(a, a) },
        tight("product of expressions", 2, { (a, b) -> (a + b) * (a - 1) * b }) { (a, b) -> product(a + b, a - 1, b) },
    )

    @TestFactory
    fun `domains and tables`(): List<DynamicTest> = listOf(
        ints("within", 2, { (a, b) -> a + b in -1..1 }) { (a, b) -> a + b within -1..1 },
        ints("within empty", 1, { false }) { (a) -> a within 1..0 },
        ints("oneOf", 2, { (a, b) -> a - b in listOf(-3L, 0L, 2L) }) { (a, b) -> a - b oneOf listOf(2, -3, 0) },
        ints("oneOf nothing", 1, { false }) { (a) -> a oneOf emptyList<Int>() },
        ints("allowed", 2, { it in listOf(listOf(1L, 2L), listOf(0L, -1L)) }) {
            allowedCombinations(it, listOf(listOf(1, 2), listOf(0, -1)))
        },
        ints("allowed nothing", 2, { false }) { allowedCombinations(it, emptyList()) },
        ints("allowed of expressions", 2, { (a, b) -> a + b == 1L && 2 * a == 2L }) { (a, b) ->
            allowedCombinations(listOf(a + b, 2 * a), listOf(listOf(1, 2)))
        },
        ints("forbidden", 2, { it != listOf(1L, 2L) }) { forbiddenCombinations(it, listOf(listOf(1, 2))) },
        ints("forbidden nothing", 2, { true }) { forbiddenCombinations(it, emptyList()) },
        ints("inverse", 4, { v -> (0..1).all { i -> (0..1).all { j -> (v[i] == j.toLong()) == (v[2 + j] == i.toLong()) } } && v.all { it in 0..1 } }) {
            inverse(it.take(2), it.drop(2))
        },
    )

    /** Accepts sequences without two ones in a row that end with a zero. */
    private fun CpModelBuilder.noTwoOnes(values: List<Expression>) =
        automaton(values, start = 0, accepting = setOf(0)) {
            transition(0, 0, to = 0)
            transition(0, 1, to = 1)
            transition(1, 0, to = 0)
        }

    private fun acceptedByAutomaton(v: List<Boolean>) = v.zipWithNext().none { (a, b) -> a && b } && !v.last()

    @TestFactory
    fun `more boolean rules`(): List<DynamicTest> = listOf(
        bools("allOf", 3, { v -> v.all { it } }) { allOf(it) },
        bools("noneOf", 3, { v -> v.none { it } }) { noneOf(it) },
        bools("noneOf vararg", 2, { (a, b) -> !a && b }) { (a, b) -> noneOf(a, !b) },
        bools("xor", 3, { v -> v.count { it } % 2 == 1 }) { xor(it) },
        bools("xor vararg", 2, { (a, b) -> a != b }) { (a, b) -> xor(a, b) },
        bools("automaton", 4, ::acceptedByAutomaton) { noTwoOnes(it) },
        bools("automaton without values", 1, { true }) { noTwoOnes(emptyList()) },
    )

    @TestFactory
    fun `equivalence with a boolean`(): List<DynamicTest> = listOf(
        iff("<=", { a, b -> a <= b }) { a, b -> a le b },
        iff(">=", { a, b -> a >= b }) { a, b -> a ge b },
        iff("=", { a, b -> a == b }) { a, b -> a eq b },
        iff("!=", { a, b -> a != b }) { a, b -> a ne b },
    )

    private fun iff(
        name: String,
        holds: (Long, Long) -> Boolean,
        constraint: CpModelBuilder.(CpIntVar, CpIntVar) -> CpLinearConstraint,
    ): DynamicTest = dynamicTest("iff $name") {
        for ((a, b) in assignments(2, domain)) for (maximize in listOf(true, false)) for (active in listOf(true, false)) for (conditionFirst in listOf(true, false)) {
            cpOptimize {
                numThreads = 1
                val flag = boolVar("flag")
                val condition = boolVar("condition")
                condition eq (if (active) 1 else 0)
                val rule = constraint(intVar("a", a..a), intVar("b", b..b))
                // In either order, the condition must reach the opposite constraint too.
                if (conditionFirst) rule onlyIf condition iff flag else rule iff flag onlyIf condition
                if (maximize) max(flag) else min(flag)
                solve()
                assertEquals(if (active) holds(a, b) else maximize, flag.booleanValue, "$a $name $b, active = $active")
            }
        }
    }

    @TestFactory
    fun `every constraint can be conditional`(): List<DynamicTest> {
        fun CpModelBuilder.fixed(name: String, at: Int) = interval(name, at..at, 3)
        val violated = mapOf<String, CpModelBuilder.() -> CpConstraint>(
            "within" to { constant(1) within 2..3 },
            "within empty" to { constant(1) within 1..0 },
            "oneOf nothing" to { constant(1) oneOf emptyList<Int>() },
            "oneOf" to { constant(1) oneOf listOf(2) },
            "implies" to { boolVar("t").also { it eq 1 }.let { it implies !it } },
            "exactlyOne" to { exactlyOne() },
            "atLeastOne" to { atLeastOne() },
            "allOf" to { boolVar("t").let { allOf(it, !it) } },
            "xor" to { xor() },
            "allDifferent" to { allDifferent(constant(1), constant(1)) },
            "allowed" to { allowedCombinations(listOf(constant(1)), listOf(listOf(2))) },
            "allowed nothing" to { allowedCombinations(listOf(constant(1)), emptyList()) },
            "forbidden" to { forbiddenCombinations(listOf(constant(1)), listOf(listOf(1))) },
            "automaton" to { noTwoOnes(listOf(constant(1), constant(1))) },
            "inverse" to { inverse(listOf(intVar("i", 1..1)), listOf(intVar("j", 0..0))) },
            "noOverlap" to { noOverlap(fixed("a", 0), fixed("b", 1)) },
            "cumulative" to { cumulative(1, fixed("a", 0) to 2) },
            "variable cumulative" to { cumulative(constant(1), mapOf(fixed("a", 0) to constant(2))) },
            "avoid" to { fixed("a", 0).avoid(1..1) },
            "reservoir" to { reservoir(0..1, events = listOf(CpEvent(constant(0), 5))) },
            "circuit" to { circuit(listOf(CpArc("a", "b", boolVar("ab")))) },
            "multipleCircuit" to { multipleCircuit("a", listOf(CpArc("a", "b", boolVar("ab")))) },
            "noOverlap2D" to { noOverlap2D(rectangle("a", 0..0, 0..0, 2, 2), rectangle("b", 1..1, 1..1, 2, 2)) },
        )
        return violated.map { (name, create) ->
            dynamicTest(name) {
                for (active in listOf(true, false)) {
                    val status = cpSolve {
                        numThreads = 1
                        val condition = boolVar("condition")
                        condition eq (if (active) 1 else 0)
                        create() onlyIf condition
                    }.status
                    assertEquals(if (active) CpSolverStatus.INFEASIBLE else CpSolverStatus.OPTIMAL, status, "active = $active")
                }
            }
        }
    }

    @TestFactory
    fun `division and lookup`(): List<DynamicTest> = listOf(
        tight("quotient", 2, { (a, b) -> (5 * a + 1) / (b + 3) }) { (a, b) -> quotient(5 * a + 1, b + 3) },
        tight("quotient by negative", 2, { (a, b) -> (5 * a + 1) / (b - 3) }) { (a, b) -> quotient(5 * a + 1, b - 3) },
        tight("quotient by number", 2, { (a, b) -> (a + 3 * b) / 2 }) { (a, b) -> quotient(a + 3 * b, 2) },
        tight("remainder", 2, { (a, b) -> (5 * a + 1) % (b + 3) }) { (a, b) -> remainder(5 * a + 1, b + 3) },
        tight("remainder of small values", 1, { (a) -> (a - 1) % 100 }) { (a) -> remainder(a - 1, 100) },
        tight("remainder by one", 1, { 0 }) { (a) -> remainder(a, 1) },
        tight("element of numbers", 1, { (a) -> listOf(7L, -4L, 0L, 9L, 2L)[(a + 2).toInt()] }) { (a) ->
            element(a + 2, listOf(7, -4, 0, 9, 2))
        },
        tight("element of expressions", 2, { (a, b) -> if (a == 0L) a + b else if (a < 0) b else 5L }) { (a, b) ->
            element(a + 2, listOf(b, b, a + b, constant(5), constant(5)))
        },
        ints("element limits its index", 1, { (a) -> a in 0..1 }) { (a) -> element(a, listOf(3, 4)) },
    )

    /** Leaves the inputs' domains open, so that the derived bounds are exercised as well. */
    private fun tight(
        name: String,
        size: Int,
        expected: (List<Long>) -> Long,
        create: CpModelBuilder.(List<CpIntVar>) -> CpIntVar,
    ): DynamicTest = dynamicTest(name) {
        for (values in assignments(size, domain)) {
            for (maximize in listOf(true, false)) {
                val actual = cpOptimize {
                    numThreads = 1
                    val variables = values.indices.map { intVar("v$it", domain) }
                    val result = create(variables)
                    variables.zip(values).forEach { (variable, value) -> variable eq value }
                    if (maximize) max(result) else min(result)
                    solve()
                    result.solutionValue
                }
                assertEquals(expected(values), actual, "$name for $values, maximize = $maximize")
            }
        }
    }
}

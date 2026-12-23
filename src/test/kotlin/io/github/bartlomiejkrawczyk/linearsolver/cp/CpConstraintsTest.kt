package io.github.bartlomiejkrawczyk.linearsolver.cp

import com.google.ortools.sat.CpSolverStatus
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

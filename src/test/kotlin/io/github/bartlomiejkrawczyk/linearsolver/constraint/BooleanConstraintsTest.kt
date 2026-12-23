package io.github.bartlomiejkrawczyk.linearsolver.constraint

import com.google.ortools.linearsolver.MPSolver.ResultStatus
import io.github.bartlomiejkrawczyk.linearsolver.expression.BooleanVariable
import io.github.bartlomiejkrawczyk.linearsolver.model.SolverConfigurationBuilder
import io.github.bartlomiejkrawczyk.linearsolver.optimize
import io.github.bartlomiejkrawczyk.linearsolver.solve
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.TestFactory

private typealias BuilderRule = SolverConfigurationBuilder.(List<BooleanVariable>) -> Unit
private typealias ConstraintRule = ConstraintBuilder.(List<BooleanVariable>) -> Constraint

/**
 * Checks each boolean helper against its truth table: every input assignment is fixed,
 * and the model must be feasible exactly when the assignment satisfies the rule.
 */
class BooleanConstraintsTest {

    private fun assignments(size: Int): List<List<Boolean>> =
        (0 until (1 shl size)).map { bits -> List(size) { bits shr it and 1 == 1 } }

    private fun isFeasible(values: List<Boolean>, rule: BuilderRule): Boolean {
        val solution = solve {
            val variables = values.indices.map { boolVar("b$it") }
            variables.zip(values).forEach { (variable, value) -> variable eq (if (value) 1 else 0) }
            rule(variables)
            min(variables.first())
        }
        return when (solution.status) {
            ResultStatus.OPTIMAL -> true
            ResultStatus.INFEASIBLE -> false
            else -> error("Unexpected status ${solution.status}")
        }
    }

    private fun builder(name: String, size: Int, expected: (List<Boolean>) -> Boolean, rule: BuilderRule): DynamicTest =
        dynamicTest("builder: $name") {
            for (values in assignments(size)) {
                assertEquals(expected(values), isFeasible(values, rule), "$name for $values")
            }
            optimize {
                rule(List(size) { boolVar("b$it") })
                assertEquals(1, constraints.size, "$name must register one constraint")
            }
        }

    private fun block(name: String, size: Int, expected: (List<Boolean>) -> Boolean, rule: ConstraintRule): DynamicTest =
        dynamicTest("constraint block: $name") {
            for (values in assignments(size)) {
                assertEquals(expected(values), isFeasible(values) { v -> constraint { rule(v) } }, "$name for $values")
            }
        }

    private val and = { v: List<Boolean> -> v.all { it } }
    private val or = { v: List<Boolean> -> v.any { it } }
    private val differ = { v: List<Boolean> -> v[0] != v[1] }
    private val none = { v: List<Boolean> -> v.none { it } }
    private val two = { v: List<Boolean> -> v.count { it } == 2 }
    private val atLeastTwo = { v: List<Boolean> -> v.count { it } >= 2 }
    private val atMostTwo = { v: List<Boolean> -> v.count { it } <= 2 }

    @TestFactory
    fun `builder scope`(): List<DynamicTest> = listOf(
        builder("requireTrue", 1, { it[0] }) { it[0].requireTrue() },
        builder("requireFalse", 1, { !it[0] }) { it[0].requireFalse() },
        builder("not(a, b)", 2, differ) { not(it[0], it[1]) },
        builder("a notEq b", 2, differ) { it[0] notEq it[1] },
        builder("and(a, b)", 2, and) { and(it[0], it[1]) },
        builder("a and b", 2, and) { it[0] and it[1] },
        builder("and array", 3, and) { it.toTypedArray().and() },
        builder("and collection", 3, and) { it.and() },
        builder("or array", 3, or) { it.toTypedArray().or() },
        builder("or collection", 3, or) { it.or() },
        builder("or(a, b)", 2, or) { or(it[0], it[1]) },
        builder("a or b", 2, or) { it[0] or it[1] },
        builder("xor(a, b)", 2, differ) { xor(it[0], it[1]) },
        builder("a xor b", 2, differ) { it[0] xor it[1] },
        builder("allOf vararg", 3, and) { allOf(it[0], it[1], it[2]) },
        builder("allOf array", 3, and) { it.toTypedArray().allOf() },
        builder("allOf collection", 3, and) { it.allOf() },
        builder("noneOf vararg", 3, none) { noneOf(it[0], it[1], it[2]) },
        builder("noneOf array", 3, none) { it.toTypedArray().noneOf() },
        builder("noneOf iterable", 3, none) { it.noneOf() },
        builder("nOf vararg", 3, two) { nOf(2, it[0], it[1], it[2]) },
        builder("nOf array", 3, two) { it.toTypedArray().nOf(2) },
        builder("nOf iterable", 3, two) { it.nOf(2) },
        builder("atLeast vararg", 3, atLeastTwo) { atLeast(2, it[0], it[1], it[2]) },
        builder("atLeast array", 3, atLeastTwo) { it.toTypedArray().atLeast(2) },
        builder("atLeast iterable", 3, atLeastTwo) { it.atLeast(2) },
        builder("atMost vararg", 3, atMostTwo) { atMost(2, it[0], it[1], it[2]) },
        builder("atMost array", 3, atMostTwo) { it.toTypedArray().atMost(2) },
        builder("atMost iterable", 3, atMostTwo) { it.atMost(2) },
    )

    @TestFactory
    fun `constraint block scope`(): List<DynamicTest> = listOf(
        block("not(a, b)", 2, differ) { not(it[0], it[1]) },
        block("a notEq b", 2, differ) { it[0] notEq it[1] },
        block("and(a, b)", 2, and) { and(it[0], it[1]) },
        block("a and b", 2, and) { it[0] and it[1] },
        block("and array", 3, and) { it.toTypedArray().and() },
        block("and collection", 3, and) { it.and() },
        block("or(a, b)", 2, or) { or(it[0], it[1]) },
        block("a or b", 2, or) { it[0] or it[1] },
        block("or array", 3, or) { it.toTypedArray().or() },
        block("or collection", 3, or) { it.or() },
        block("xor(a, b)", 2, differ) { xor(it[0], it[1]) },
        block("a xor b", 2, differ) { it[0] xor it[1] },
        block("allOf vararg", 3, and) { allOf(it[0], it[1], it[2]) },
        block("allOf array", 3, and) { it.toTypedArray().allOf() },
        block("allOf collection", 3, and) { it.allOf() },
        block("noneOf vararg", 3, none) { noneOf(it[0], it[1], it[2]) },
        block("noneOf array", 3, none) { it.toTypedArray().noneOf() },
        block("noneOf iterable", 3, none) { it.noneOf() },
        block("nOf vararg", 3, two) { nOf(2, it[0], it[1], it[2]) },
        block("nOf array", 3, two) { it.toTypedArray().nOf(2) },
        block("nOf iterable", 3, two) { it.nOf(2) },
        block("atLeast vararg", 3, atLeastTwo) { atLeast(2, it[0], it[1], it[2]) },
        block("atLeast array", 3, atLeastTwo) { it.toTypedArray().atLeast(2) },
        block("atLeast iterable", 3, atLeastTwo) { it.atLeast(2) },
        block("atMost vararg", 3, atMostTwo) { atMost(2, it[0], it[1], it[2]) },
        block("atMost array", 3, atMostTwo) { it.toTypedArray().atMost(2) },
        block("atMost iterable", 3, atMostTwo) { it.atMost(2) },
    )

    private fun derived(
        name: String,
        size: Int,
        expected: (List<Boolean>) -> Boolean,
        create: SolverConfigurationBuilder.(List<BooleanVariable>) -> BooleanVariable,
    ): DynamicTest = dynamicTest(name) {
        for (values in assignments(size)) {
            // Both directions, so that the constraints alone must determine the value.
            for (maximize in listOf(true, false)) {
                lateinit var result: BooleanVariable
                solve {
                    val variables = values.indices.map { boolVar("b$it") }
                    variables.zip(values).forEach { (variable, value) -> variable eq (if (value) 1 else 0) }
                    result = create(variables)
                    if (maximize) max(result) else min(result)
                }
                assertEquals(expected(values), result.booleanValue, "$name for $values, maximize = $maximize")
            }
        }
    }

    @TestFactory
    fun `derived variables`(): List<DynamicTest> = listOf(
        derived("notVar", 1, { !it[0] }) { notVar(it[0]).first },
        derived("andVar", 2, and) { andVar(it[0], it[1]).first },
        derived("andVar vararg", 3, and) { andVar(it[0], it[1], it[2]).first },
        derived("orVar", 2, or) { orVar(it[0], it[1]).first },
        derived("orVar vararg", 3, or) { orVar(it[0], it[1], it[2]).first },
        derived("xorVars xor", 2, differ) { xorVars(it[0], it[1]).first },
        derived("xorVars and", 2, and) { xorVars(it[0], it[1]).second },
    )
}

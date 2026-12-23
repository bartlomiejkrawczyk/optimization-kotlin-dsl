package io.github.bartlomiejkrawczyk.linearsolver.expression

import io.github.bartlomiejkrawczyk.linearsolver.model.OptimizerExtensions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import org.junit.jupiter.api.assertThrows

/**
 * Overloads are resolved by static type, so each operand combination is written out explicitly.
 * Every result is compared by its normalized terms: zero coefficients are ignored.
 */
class ExpressionOperatorsTest : OptimizerExtensions {

    private val x: Variable = NumericVariable(VariableName("x"))
    private val y: Variable = NumericVariable(VariableName("y"))
    private val px = Parameter(VariableName("x"), 3.0)
    private val py = Parameter(VariableName("y"), 5.0)
    private val linear: Expression =
        LinearExpression(mapOf(VariableName("x") to 2.0, VariableName("y") to 7.0), 11.0)

    private fun check(name: String, actual: Expression, x: Double = 0.0, y: Double = 0.0, constant: Double = 0.0): DynamicTest =
        dynamicTest(name) {
            val expected = mapOf("x" to x, "y" to y).filterValues { it != 0.0 }
            val terms = actual.coefficients.mapKeys { it.key.value }.filterValues { it != 0.0 }
            assertEquals(expected, terms)
            assertEquals(constant, actual.constant)
        }

    @TestFactory
    fun addition(): List<DynamicTest> = listOf(
        check("x + x", x + x, x = 2.0),
        check("x + y", x + y, x = 1.0, y = 1.0),
        check("x + 3x", x + px, x = 4.0),
        check("x + 5y", x + py, x = 1.0, y = 5.0),
        check("x + linear", x + linear, x = 3.0, y = 7.0, constant = 11.0),
        check("x + 2", x + 2, x = 1.0, constant = 2.0),
        check("2 + x", 2 + x, x = 1.0, constant = 2.0),
        check("3x + x", px + x, x = 4.0),
        check("3x + y", px + y, x = 3.0, y = 1.0),
        check("3x + 3x", px + px, x = 6.0),
        check("3x + 5y", px + py, x = 3.0, y = 5.0),
        check("3x + linear", px + linear, x = 5.0, y = 7.0, constant = 11.0),
        check("3x + 2", px + 2, x = 3.0, constant = 2.0),
        check("2 + 3x", 2 + px, x = 3.0, constant = 2.0),
        check("linear + x", linear + x, x = 3.0, y = 7.0, constant = 11.0),
        check("linear + 3x", linear + px, x = 5.0, y = 7.0, constant = 11.0),
        check("linear + linear", linear + linear, x = 4.0, y = 14.0, constant = 22.0),
        check("linear + 2", linear + 2, x = 2.0, y = 7.0, constant = 13.0),
        check("2 + linear", 2 + linear, x = 2.0, y = 7.0, constant = 13.0),
    )

    @TestFactory
    fun subtraction(): List<DynamicTest> = listOf(
        check("x - x", x - x),
        check("x - y", x - y, x = 1.0, y = -1.0),
        check("x - 3x", x - px, x = -2.0),
        check("x - 5y", x - py, x = 1.0, y = -5.0),
        check("x - linear", x - linear, x = -1.0, y = -7.0, constant = -11.0),
        check("x - 2", x - 2, x = 1.0, constant = -2.0),
        check("2 - x", 2 - x, x = -1.0, constant = 2.0),
        check("3x - x", px - x, x = 2.0),
        check("3x - y", px - y, x = 3.0, y = -1.0),
        check("3x - 3x", px - px),
        check("3x - 5y", px - py, x = 3.0, y = -5.0),
        check("3x - linear", px - linear, x = 1.0, y = -7.0, constant = -11.0),
        check("3x - 2", px - 2, x = 3.0, constant = -2.0),
        check("2 - 3x", 2 - px, x = -3.0, constant = 2.0),
        check("linear - x", linear - x, x = 1.0, y = 7.0, constant = 11.0),
        check("linear - 3x", linear - px, x = -1.0, y = 7.0, constant = 11.0),
        check("linear - linear", linear - linear),
        check("linear - 2", linear - 2, x = 2.0, y = 7.0, constant = 9.0),
        check("2 - linear", 2 - linear, x = -2.0, y = -7.0, constant = -9.0),
    )

    @TestFactory
    fun scaling(): List<DynamicTest> = listOf(
        check("-x", -x, x = -1.0),
        check("-(3x)", -px, x = -3.0),
        check("-linear", -linear, x = -2.0, y = -7.0, constant = -11.0),
        check("x * 2", x * 2, x = 2.0),
        check("2 * x", 2 * x, x = 2.0),
        check("2 x x", 2 x x, x = 2.0),
        check("2 x \"x\"", 2 x "x", x = 2.0),
        check("3x * 2", px * 2, x = 6.0),
        check("2 * 3x", 2 * px, x = 6.0),
        check("linear * 2", linear * 2, x = 4.0, y = 14.0, constant = 22.0),
        check("2 * linear", 2 * linear, x = 4.0, y = 14.0, constant = 22.0),
        check("x * 0", x * 0),
        check("0 * x", 0 * x),
        check("3x * 0", px * 0),
        check("0 * 3x", 0 * px),
        check("linear * 0", linear * 0),
        check("0 * linear", 0 * linear),
        check("x / 2", x / 2, x = 0.5),
        check("3x / 2", px / 2, x = 1.5),
        check("linear / 2", linear / 2, x = 1.0, y = 3.5, constant = 5.5),
    )

    @TestFactory
    fun aggregation(): List<DynamicTest> = listOf(
        check("sum(x, y, x)", sum(x, y, x), x = 2.0, y = 1.0),
        check("sum(list)", sum(listOf(x, px, linear)), x = 6.0, y = 7.0, constant = 11.0),
        check("list.sum()", listOf(x, px, linear).sum(), x = 6.0, y = 7.0, constant = 11.0),
        check("array.sum()", arrayOf(x, y).sum(), x = 1.0, y = 1.0),
        check("avg(x, y)", avg(x, y), x = 0.5, y = 0.5),
        check("avg(list)", avg(listOf(x, linear)), x = 1.5, y = 3.5, constant = 5.5),
        check("list.avg()", listOf(x, y).avg(), x = 0.5, y = 0.5),
        check("array.avg()", arrayOf(x, y).avg(), x = 0.5, y = 0.5),
    )

    @Test
    fun `numbered variables are named after their index`() {
        assertEquals(Parameter(VariableName("x4"), 3.0), 3 x 4)
    }

    @Test
    fun `operators should not modify their operands`() {
        linear + x
        linear - px
        assertEquals(LinearExpression(mapOf(VariableName("x") to 2.0, VariableName("y") to 7.0), 11.0), linear)
    }

    @Test
    fun `expressions should be printed in algebraic form`() {
        val terms = mapOf(VariableName("x") to 2.0, VariableName("y") to -1.5)
        assertEquals("2 x - 1.5 y - 5", LinearExpression(terms, -5.0).toString())
        assertEquals("x - y", (x - y).toString())
        assertEquals("0", LinearExpression().toString())
        assertEquals("-x", (-x).toString())
        assertEquals("3 x", px.toString())
    }

    @Test
    fun `solution value is not available before solving`() {
        assertThrows<IllegalStateException> { x.solutionValue }
    }

    @TestFactory
    fun `sum of nothing should be zero`() = listOf(
        check("sum()", sum<Expression>()),
        check("sum(list)", sum(emptyList<Expression>())),
        check("list.sum()", emptyList<Expression>().sum()),
        check("array.sum()", emptyArray<Expression>().sum()),
    )

    @Test
    fun `average of nothing should be rejected`() {
        val averages = listOf<() -> Expression>(
            { avg<Expression>() },
            { avg(emptyList<Expression>()) },
            { emptyList<Expression>().avg() },
            { emptyArray<Expression>().avg() },
        )
        for (average in averages) assertThrows<IllegalArgumentException> { average() }
    }
}

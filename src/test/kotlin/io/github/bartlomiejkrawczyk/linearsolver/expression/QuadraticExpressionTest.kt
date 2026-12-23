package io.github.bartlomiejkrawczyk.linearsolver.expression

import io.github.bartlomiejkrawczyk.linearsolver.model.SolverConfigurationBuilder
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class QuadraticExpressionTest {

    private val x = NumericVariable(VariableName("x"))
    private val y = NumericVariable(VariableName("y"))
    private val xx = VariablePair(x.name, x.name)
    private val xy = VariablePair(x.name, y.name)

    private fun check(expected: QuadraticExpression, actual: Polynomial) {
        fun <K> Map<K, Double>.nonZero() = filterValues { it != 0.0 }
        assertEquals(expected.quadraticCoefficients, actual.quadraticCoefficients.nonZero())
        assertEquals(expected.coefficients, actual.coefficients.nonZero())
        assertEquals(expected.constant, actual.constant, 0.0) // the delta makes -0.0 equal to 0.0
    }

    private fun dsl(block: SolverConfigurationBuilder.() -> Unit) = SolverConfigurationBuilder().block()

    @Test
    fun `products of sums should be expanded`() {
        check(
            QuadraticExpression(mapOf(xx to 2.0, xy to -1.0), mapOf(x.name to -5.0, y.name to 4.0), -12.0),
            (x + -4) * (2 * x.name - y + 3),
        )
        check(QuadraticExpression(mapOf(xx to 1.0), mapOf(x.name to 2.0), 1.0), (x + 1) * (x + 1))
        check(QuadraticExpression(mapOf(xx to 1.0), emptyMap(), -1.0), (x + 1) * (x - 1))
    }

    private operator fun Int.times(name: VariableName) = Parameter(name, toDouble())

    @Test
    fun `order of factors should not matter`() {
        assertEquals(x * y, y * x)
        check(QuadraticExpression(), x * y - y * x)
    }

    @Test
    fun `numbers and linear expressions should combine on both sides`() = dsl {
        val square = x * x
        check(QuadraticExpression(mapOf(xx to 3.0), emptyMap(), 0.0), 3 * square)
        check(QuadraticExpression(mapOf(xx to 3.0), emptyMap(), 0.0), square * 3)
        check(QuadraticExpression(mapOf(xx to 6.0), emptyMap(), 0.0), 2 * x * 3 * x)
        check(QuadraticExpression(mapOf(xx to 0.5), emptyMap(), 0.0), square / 2)
        check(QuadraticExpression(mapOf(xx to -1.0), emptyMap(), 0.0), -square)
        check(QuadraticExpression(mapOf(xx to 1.0), emptyMap(), 5.0), 5 + square)
        check(QuadraticExpression(mapOf(xx to 1.0), emptyMap(), -5.0), square - 5)
        check(QuadraticExpression(mapOf(xx to -1.0), emptyMap(), 5.0), 5 - square)
        for (linear in listOf(x, 1 * x, x + 0)) {
            check(QuadraticExpression(mapOf(xx to 1.0), mapOf(x.name to 1.0), 0.0), square + linear)
            check(QuadraticExpression(mapOf(xx to 1.0), mapOf(x.name to 1.0), 0.0), linear + square)
            check(QuadraticExpression(mapOf(xx to 1.0), mapOf(x.name to -1.0), 0.0), square - linear)
            check(QuadraticExpression(mapOf(xx to -1.0), mapOf(x.name to 1.0), 0.0), linear - square)
        }
        check(QuadraticExpression(mapOf(xx to 1.0, xy to 1.0), emptyMap(), 0.0), square + x * y)
    }

    @Test
    fun `sum should mix quadratic and linear expressions`() = dsl {
        val expected = QuadraticExpression(mapOf(xx to 1.0, xy to 1.0), mapOf(y.name to 1.0), 0.0)
        check(expected, sum(x * x, x * y, y))
        check(expected, sum(listOf(x * x, x * y, y)))
        check(expected, listOf(x * x, x * y, y).sum())
        check(QuadraticExpression(), emptyList<QuadraticExpression>().sum())
        // Linear sums must stay linear.
        val linear: Expression = listOf(x, y).sum()
        check(QuadraticExpression(emptyMap(), mapOf(x.name to 1.0, y.name to 1.0), 0.0), linear)
    }

    @Test
    fun `quadratic expressions should be readable`() = dsl {
        assertEquals("x^2 - 2 x*y + 3 x - 1", (x * x - 2 * x * y + 3 * x - 1).toString())
        assertEquals("0", QuadraticExpression().toString())
    }
}

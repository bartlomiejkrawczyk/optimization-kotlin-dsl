package io.github.bartlomiejkrawczyk.linearsolver.constraint

import io.github.bartlomiejkrawczyk.linearsolver.expression.NumericVariable
import io.github.bartlomiejkrawczyk.linearsolver.model.SolverConfigurationBuilder
import io.github.bartlomiejkrawczyk.linearsolver.optimize
import io.github.bartlomiejkrawczyk.linearsolver.solve
import io.github.bartlomiejkrawczyk.linearsolver.solver.SolverType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class RangeTest {

    private fun limits(
        type: SolverType = SolverType.SCIP,
        rule: SolverConfigurationBuilder.(NumericVariable, NumericVariable) -> Unit,
    ): List<Double> = listOf(false, true).map { maximize ->
        solve {
            solver(type)
            val x = numVar("x", lowerBound = 0, upperBound = 50)
            val y = numVar("y", lowerBound = 0, upperBound = 50)
            rule(x, y)
            if (maximize) max(x + y) else min(x + y)
        }.objectiveValue
    }

    private fun check(expected: List<Double>, actual: List<Double>) {
        expected.zip(actual).forEach { (a, b) -> assertEquals(a, b, 1e-3) }
    }

    @Test
    fun `value should stay within the range`() {
        for (type in listOf(SolverType.SCIP, SolverType.GLOP, SolverType.CBC, SolverType.CLP)) {
            check(listOf(1.0, 5.0), limits(type) { x, y -> x + y within 1..5 })
            check(listOf(0.5, 2.5), limits(type) { x, y -> x + y within 0.5..2.5 })
            check(listOf(3.0, 3.0), limits(type) { x, y -> x + y within 3..3 })
            check(listOf(1.0, 5.0), limits(type) { x, y -> x + y + 10 within 11..15 })
            check(listOf(1.0, 5.0), limits(type) { x, y -> "sum" { x + y within 1..5 } })
        }
        check(listOf(2.0, 100.0), limits { x, y -> x + y within 2.0..Double.POSITIVE_INFINITY })
        check(listOf(0.0, 2.0), limits { x, y -> x + y - 1 within Double.NEGATIVE_INFINITY..1.0 })
    }

    @Test
    fun `quadratic value should stay within the range`() {
        check(listOf(2.0, 3.0), limits { x, y ->
            y eq 0
            x * x within 4..9
        })
    }

    @Test
    fun `range should be one readable constraint`() {
        optimize {
            val x = numVar("x")
            val y = numVar("y")
            assertEquals("1 <= x + y <= 5", (x + y within 1..5).toString())
            assertEquals("sum: 0.5 <= x <= 2.5", "sum" { x within 0.5..2.5 }.toString())
            assertEquals(2, constraints.size)
        }
    }

    @Test
    fun `empty ranges should be rejected`() {
        optimize {
            val x = numVar("x")
            assertThrows<IllegalArgumentException> { x within 5..1 }
            assertThrows<IllegalArgumentException> { x within 2.0..Double.NaN }
            assertThrows<IllegalArgumentException> { constraint(x, x, Relationship.WITHIN) }
            assertTrue(constraints.isEmpty())
        }
    }
}

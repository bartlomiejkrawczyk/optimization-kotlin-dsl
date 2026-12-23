package io.github.bartlomiejkrawczyk.linearsolver.model

import io.github.bartlomiejkrawczyk.linearsolver.expression.LinearExpression
import io.github.bartlomiejkrawczyk.linearsolver.expression.NumericVariable
import io.github.bartlomiejkrawczyk.linearsolver.optimize
import io.github.bartlomiejkrawczyk.linearsolver.solve
import io.github.bartlomiejkrawczyk.linearsolver.solver.SolverType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ExactFunctionTest {

    private val delta = 1e-3

    /** Checks the smallest and largest result for x in 1..4 and y in -9..2, so neither direction pushes it both ways. */
    private fun check(
        smallest: Double,
        largest: Double,
        function: SolverConfigurationBuilder.(NumericVariable, NumericVariable) -> NumericVariable,
    ) {
        for (maximize in listOf(false, true)) {
            val solution = solve {
                val result = function(
                    numVar("x", lowerBound = 1, upperBound = 4),
                    numVar("y", lowerBound = -9, upperBound = 2),
                )
                if (maximize) max(result) else min(result)
            }
            assertEquals(if (maximize) largest else smallest, solution.objectiveValue, delta, "maximize = $maximize")
        }
    }

    @Test
    fun `maxOf should be exact in both directions`() {
        check(1.0, 4.0) { x, y -> maxOf(x, y) }
        check(1.0, 4.0) { x, y -> maxOf(listOf(x, y)) }
        check(3.0, 9.0) { x, y -> maxOf(x + 2, -y) }
        check(3.0, 4.0) { x, _ -> maxOf(x, LinearExpression(constant = 3.0)) }
        check(1.0, 4.0) { x, _ -> maxOf(x) }
        check(1.0, 4.0) { x, _ -> maxOf(x, x, x + 0) }
        check(5.0, 5.0) { _, _ -> maxOf(LinearExpression(constant = 5.0), LinearExpression(constant = -5.0)) }
    }

    @Test
    fun `minOf should be exact in both directions`() {
        check(-9.0, 2.0) { x, y -> minOf(x, y) }
        check(-9.0, 2.0) { x, y -> minOf(listOf(x, y)) }
        check(1.0, 3.0) { x, _ -> minOf(x, LinearExpression(constant = 3.0)) }
    }

    @Test
    fun `abs should be exact in both directions`() {
        check(0.0, 9.0) { _, y -> abs(y) }
        check(1.0, 4.0) { x, _ -> abs(-x) }
        check(0.0, 13.0) { x, y -> abs(x - y) }
        check(2.0, 2.0) { _, _ -> abs(LinearExpression(constant = -2.0)) }
        check(1.0, 9.0) { x, y -> maxOf(x, abs(y)) }
    }

    @Test
    fun `result should be exact when nothing pushes it`() {
        optimize {
            val x = numVar("x")
            val y = numVar("y")
            x eq -3
            y eq -8
            val largest = maxOf(x, y)
            val smallest = minOf(x, y)
            val distance = abs(x - y)
            solve()
            assertEquals(-3.0, largest.solutionValue, delta)
            assertEquals(-8.0, smallest.solutionValue, delta)
            assertEquals(5.0, distance.solutionValue, delta)
        }
    }

    @Test
    fun `results should work in conditional constraints`() {
        optimize {
            val x = numVar("x", lowerBound = -10, upperBound = 10)
            val near = boolVar("near")
            abs(x) le 3 onlyIf near
            max(x + 20 * near)
            assertEquals(23.0, solve().objectiveValue, delta)
        }
    }

    @Test
    fun `functions should be printed and cleared`() {
        optimize {
            val x = numVar("x")
            abs(x - 1)
            maxOf(x, 2 * x)
            assertTrue("= abs(x - 1)" in toString())
            assertTrue("= max(x, 2 x)" in toString())
            clear()
            max(numVar("x", upperBound = 1))
            assertEquals(1.0, solve().objectiveValue, delta)
        }
    }

    @Test
    fun `functions should be rejected where they cannot work`() {
        optimize {
            assertThrows<IllegalArgumentException> { maxOf(emptyList()) }
            assertThrows<IllegalArgumentException> { minOf(emptyList()) }
            assertTrue(variables.isEmpty())
            solver(SolverType.GLOP)
            max(abs(numVar("x", upperBound = 1)))
            assertTrue("SCIP" in assertThrows<IllegalStateException> { solve() }.message!!)
        }
    }
}

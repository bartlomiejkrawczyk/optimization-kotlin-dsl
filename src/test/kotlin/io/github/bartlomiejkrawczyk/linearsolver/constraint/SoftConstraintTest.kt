package io.github.bartlomiejkrawczyk.linearsolver.constraint

import io.github.bartlomiejkrawczyk.linearsolver.expression.NumericVariable
import io.github.bartlomiejkrawczyk.linearsolver.model.SolverConfigurationBuilder
import io.github.bartlomiejkrawczyk.linearsolver.optimize
import io.github.bartlomiejkrawczyk.linearsolver.solver.SolverType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class SoftConstraintTest {

    private val delta = 1e-3
    private val solvers = listOf(SolverType.SCIP, SolverType.GLOP, SolverType.CBC, SolverType.CLP)

    /** Fixes hours to [hours] and returns the violation of [rule], checking that it is charged. */
    private fun violation(
        hours: Int,
        type: SolverType = SolverType.SCIP,
        rule: SolverConfigurationBuilder.(NumericVariable) -> SoftConstraint,
    ): Double = optimize {
        solver(type)
        val x = numVar("hours")
        x eq hours
        val soft = rule(x)
        for (maximize in listOf(false, true)) {
            if (maximize) max(2 * x) else min(2 * x)
            val expected = 2 * hours + (if (maximize) -1 else 1) * soft.penalty * run {
                val solution = solve()
                // The variables for the violation stay hidden.
                assertEquals(variables.size, solution.config.variables.size)
                soft.violation
            }
            assertEquals(expected, solve().objectiveValue, delta)
        }
        soft.violation
    }

    @Test
    fun `violation should be measured and charged`() {
        for (type in solvers) {
            assertEquals(5.0, violation(45, type) { softly(5) { it le 40 } }, delta, "$type")
            assertEquals(0.0, violation(30, type) { softly(5) { it le 40 } }, delta, "$type")
            assertEquals(10.0, violation(30, type) { softly(5) { it ge 40 } }, delta, "$type")
            assertEquals(0.0, violation(45, type) { softly(5) { it ge 40 } }, delta, "$type")
            assertEquals(5.0, violation(45, type) { softly(0.5) { it eq 40 } }, delta, "$type")
            assertEquals(10.0, violation(30, type) { softly(0.5) { it eq 40 } }, delta, "$type")
            assertEquals(3.0, violation(7, type) { softly(2) { it within 10..20 } }, delta, "$type")
            assertEquals(0.0, violation(15, type) { softly(2) { it within 10..20 } }, delta, "$type")
            assertEquals(4.0, violation(24, type) { softly(2) { it within 10..20 } }, delta, "$type")
        }
    }

    @Test
    fun `rules that need SCIP should be softened`() {
        assertEquals(9.0, violation(5) { softly(1) { it * it le 16 } }, delta)
        for (on in listOf(0, 1)) {
            for (inside in listOf(true, false)) {
                val violation = violation(5) { hours ->
                    val active = boolVar("active").also { fixed -> fixed eq on }
                    if (inside) softly(1) { hours le 3 onlyIf active } else softly(1) { hours le 3 } onlyIf active
                }
                assertEquals(2.0 * on, violation, delta)
            }
        }
    }

    @Test
    fun `solver should weigh penalties against the objective`() {
        for (type in solvers) {
            optimize {
                solver(type)
                val x = numVar("x", lowerBound = 0, upperBound = 10)
                // Registered before the objective, so the order must not matter.
                val soft = softly(penalty = 2, name = "limit") { x le 4 }
                max(3 * x)
                val solution = solve()
                assertEquals(10.0, x.solutionValue, delta)
                assertEquals(6.0, soft.violation, delta)
                assertEquals(18.0, solution.objectiveValue, delta)
                assertTrue("limit: x <= 4 (penalty 2 per unit)" in solution.toString())
                assertTrue("limit: x <= 4 (penalty 2 per unit)" in toString())

                max(1 * x)
                assertEquals(4.0, solve().objectiveValue, delta)
                assertEquals(0.0, soft.violation, delta)
            }
        }
    }

    @Test
    fun `penalties should be minimized without an objective`() {
        optimize {
            val x = numVar("x", lowerBound = 0, upperBound = 10)
            val high = softly(1) { x ge 8 }
            val low = softly(3) { x le 5 }
            val solution = solve()
            assertEquals(3.0, solution.objectiveValue, delta)
            assertEquals(3.0, high.violation, delta)
            assertEquals(0.0, low.violation, delta)
        }
    }

    @Test
    fun `violation should not be readable without a solution`() {
        optimize {
            val x = numVar("x", lowerBound = 0, upperBound = 10)
            val soft = softly(1) { x ge 12 }
            assertThrows<IllegalStateException> { soft.violation }
            solve()
            assertEquals(2.0, soft.violation, delta)

            val conflict = x ge 11
            assertFalse(solve().hasSolution)
            assertThrows<IllegalStateException> { soft.violation }
            assertEquals(listOf(conflict), explainInfeasibility())
        }
    }

    @Test
    fun `invalid soft constraints should be rejected`() {
        optimize {
            val x = numVar("x", upperBound = 1)
            for (penalty in listOf(0, -1, Double.NaN, Double.POSITIVE_INFINITY)) {
                assertThrows<IllegalArgumentException> { softly(penalty) { x le 1 } }
            }
            val hard = x ge 0
            assertThrows<IllegalArgumentException> { softly(1) { hard } }
            assertThrows<IllegalArgumentException> { softly(1) { x le 1; x ge 0 } }
            softly(1) { x ge 100 }
            clear()
            max(numVar("x", upperBound = 1))
            assertEquals(1.0, solve().objectiveValue, delta)
        }
    }

    /** Keeps the example in README.md correct. */
    @Test
    fun `readme example should work`() {
        optimize {
            val hours = numVar("hours", lowerBound = 0)
            val temps = numVar("temps", lowerBound = 0)
            hours + temps ge 45

            val overtime = softly(penalty = 5) { hours le 40 }
            min(20 * hours + 28 * temps)
            solve()

            assertEquals(5.0, overtime.violation, delta)
        }
    }
}

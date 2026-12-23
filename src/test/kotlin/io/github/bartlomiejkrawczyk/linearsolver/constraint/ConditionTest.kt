package io.github.bartlomiejkrawczyk.linearsolver.constraint

import com.google.ortools.linearsolver.MPSolver.ResultStatus
import io.github.bartlomiejkrawczyk.linearsolver.expression.BooleanVariable
import io.github.bartlomiejkrawczyk.linearsolver.expression.NumericVariable
import io.github.bartlomiejkrawczyk.linearsolver.expression.VariableName
import io.github.bartlomiejkrawczyk.linearsolver.model.SolverConfigurationBuilder
import io.github.bartlomiejkrawczyk.linearsolver.optimize
import io.github.bartlomiejkrawczyk.linearsolver.solve
import io.github.bartlomiejkrawczyk.linearsolver.solver.SolverType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class ConditionTest {

    private val delta = 1e-3

    /** Smallest and largest x in 0..10 under [rule], for fixed values of a and b. */
    private fun limits(
        a: Boolean,
        b: Boolean,
        rule: SolverConfigurationBuilder.(NumericVariable, BooleanVariable, BooleanVariable) -> Constraint,
    ): List<Double> = listOf(false, true).map { maximize ->
        solve {
            val x = numVar("x", lowerBound = 0, upperBound = 10)
            val first = boolVar("a")
            val second = boolVar("b")
            first eq (if (a) 1 else 0)
            second eq (if (b) 1 else 0)
            rule(x, first, second)
            if (maximize) max(x) else min(x)
        }.objectiveValue
    }

    @Test
    fun `constraint should apply exactly when all conditions are true`() {
        val rules: Map<List<Double>, SolverConfigurationBuilder.(NumericVariable) -> Constraint> = mapOf(
            listOf(0.0, 3.0) to { x -> x le 3 },
            listOf(4.0, 10.0) to { x -> x ge 4 },
            listOf(5.0, 5.0) to { x -> x eq 5 },
            listOf(2.0, 6.0) to { x -> x within 2..6 },
            listOf(2.0, 3.0) to { x -> x * x within 4..9 },
            listOf(0.0, 4.0) to { x -> "named" { x * x + 1 le 17 } },
        )
        for (a in listOf(true, false)) for (b in listOf(true, false)) {
            for ((limited, rule) in rules) {
                fun check(applies: Boolean, actual: List<Double>) {
                    val expected = if (applies) limited else listOf(0.0, 10.0)
                    expected.zip(actual).forEach { (e, x) -> assertEquals(e, x, delta, "a = $a, b = $b, $limited") }
                }
                check(a, limits(a, b) { x, first, _ -> rule(x) onlyIf first })
                check(!a, limits(a, b) { x, first, _ -> rule(x) onlyIf !first })
                check(a, limits(a, b) { x, first, _ -> rule(x) onlyIf !!first })
                check(a && b, limits(a, b) { x, first, second -> rule(x) onlyIf first onlyIf second })
                check(a && !b, limits(a, b) { x, first, second -> rule(x).onlyIf(first, !second) })
                check(!a && !b, limits(a, b) { x, first, second -> rule(x) onlyIf !first onlyIf !second })
                check(a, limits(a, b) { x, first, _ -> rule(x) onlyIf first onlyIf first })
                check(false, limits(a, b) { x, first, _ -> rule(x) onlyIf first onlyIf !first })
            }
        }
    }

    @Test
    fun `solver should choose the condition`() {
        optimize {
            // Opening costs 50 and allows shipping, which earns 3 per unit.
            val shipped = numVar("shipped", lowerBound = 0, upperBound = 100)
            val open = boolVar("open")
            "closed" { shipped eq 0 onlyIf !open }
            "small truck" { shipped le 20 onlyIf open }
            max(3 * shipped - 50 * open)
            assertEquals(10.0, solve().objectiveValue, delta)
            assertTrue(open.booleanValue)
            assertFalse((!open).booleanValue)

            max(2 * shipped - 50 * open)
            val solution = solve()
            assertEquals(0.0, solution.objectiveValue, delta)
            assertFalse(open.booleanValue)
            assertEquals(1.0, solution.value(!open), delta)
        }
    }

    @Test
    fun `unbounded variables should be supported`() {
        val solution = solve {
            val x = numVar("x")
            val on = boolVar("on")
            on eq 1
            x ge -1234567 onlyIf on
            min(x)
        }
        assertEquals(-1234567.0, solution.objectiveValue, 1.0)
    }

    @Test
    fun `constraint without variables should decide its condition`() {
        optimize {
            val on = boolVar("on")
            on - on eq 1 onlyIf on
            max(on)
            assertEquals(0.0, solve().objectiveValue, delta)
        }
    }

    @Test
    fun `contradicting conditions should be infeasible`() {
        optimize {
            val x = numVar("x")
            val on = boolVar("on")
            on eq 1
            x le 1 onlyIf on
            x ge 2 onlyIf on
            assertEquals(ResultStatus.INFEASIBLE, solve().status)
        }
    }

    @Test
    fun `conditions should be kept by copies and printed`() {
        optimize {
            val a = boolVar("a")
            val b = boolVar("b")
            val constraint = numVar("x") le 3 onlyIf a
            val copy = constraint.copy()
            constraint onlyIf !b
            assertEquals("x <= 3 only if a and !b", constraint.toString())
            assertEquals("x <= 3 only if a", copy.toString())
            assertEquals("1 <= y <= 2 only if a", (numVar("y") within 1..2 onlyIf a).toString())
        }
    }

    @Test
    fun `conditions should never be ignored`() {
        for (type in listOf(SolverType.GLOP, SolverType.CBC, SolverType.SAT, SolverType.CLP)) {
            optimize {
                solver(type)
                val x = numVar("x", upperBound = 9)
                x le 3 onlyIf boolVar("a")
                max(x)
                assertTrue("SCIP" in assertThrows<IllegalStateException> { solve() }.message!!)
            }
        }
        optimize {
            val x = numVar("x", upperBound = 9)
            x le 3 onlyIf boolVar("a")
            max(x)
            assertThrows<IllegalStateException> { build() }
            assertThrows<UnsupportedOperationException> { solve().exportModelAsLpFormat() }
            x le 3 onlyIf BooleanVariable(VariableName("unknown"))
            assertTrue("unknown" in assertThrows<IllegalStateException> { solve() }.message!!)
        }
    }

    @Test
    fun `hidden variables should not be visible`() {
        optimize {
            val x = numVar("x", lowerBound = 0, upperBound = 9)
            val a = boolVar("a")
            val b = boolVar("b")
            x * x le 4 onlyIf a onlyIf b
            max(x + 100 * a + 100 * b)
            // Hints cannot cover the hidden variables.
            x hint 2
            val solution = solve()
            assertEquals(202.0, solution.objectiveValue, delta)
            assertEquals(3, variables.size)
            assertEquals(3, solution.config.variables.size)
        }
    }

    /** Keeps the example in README.md correct. */
    @Test
    fun `readme example should work`() {
        val solution = solve {
            val north = numVar("north", lowerBound = 0, upperBound = 100)
            val south = numVar("south", lowerBound = 0, upperBound = 100)
            val open = boolVar("open") // whether the north warehouse is open

            north eq 0 onlyIf !open
            north ge 20 onlyIf open
            north + south eq 90
            abs(north - south) le 30

            min(2 * north + 3 * south + 40 * open)
        }
        assertEquals(60.0, solution["north"], delta)
        assertEquals(250.0, solution.objectiveValue, delta)
    }
}

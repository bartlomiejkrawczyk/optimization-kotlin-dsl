package io.github.bartlomiejkrawczyk.linearsolver.cp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.math.abs

class CpSoftConstraintTest {

    /** [distance] is how far x = value is from satisfying the constraint. */
    private data class Rule(val create: CpModelBuilder.(CpIntVar) -> CpConstraint, val distance: (Int) -> Int)

    @Test
    fun `violations should match brute force`() {
        val rules = listOf(
            Rule({ x -> x le 4 }) { v -> maxOf(0, v - 4) },
            Rule({ x -> x ge 4 }) { v -> maxOf(0, 4 - v) },
            Rule({ x -> 2 * x + 1 eq 7 }) { v -> abs(2 * v - 6) },
            Rule({ x -> x within 3..5 }) { v -> maxOf(0, 3 - v, v - 5) },
            Rule({ x -> x le 100 }) { _ -> 0 },
            Rule({ x -> x ge 100 }) { v -> 100 - v },
        )
        for ((create, distance) in rules) for (value in 0..8) for (on in listOf(true, false)) {
            cpOptimize {
                val x = intVar("x", 0..8)
                val active = boolVar("active")
                x eq value
                active eq (if (on) 1 else 0)
                val soft = softly(penalty = 3) { create(x) onlyIf active }
                min(2 * x)
                val expected = if (on) distance(value) else 0
                assertEquals(2.0 * value + 3 * expected, solve().objectiveValue, 1e-6)
                assertEquals(expected.toLong(), soft.violation)
                max(2 * x)
                assertEquals(2.0 * value - 3 * expected, solve().objectiveValue, 1e-6)
            }
        }
    }

    @Test
    fun `penalties should work without an objective and with fractions`() {
        cpOptimize {
            val x = intVar("x", 0..10)
            val high = softly(0.5) { x ge 8 }
            val low = softly(1.5, name = "low") { x le 5 }
            val solution = solve()
            assertEquals(1.5, solution.objectiveValue, 1e-6)
            assertEquals(3L, high.violation)
            assertEquals(0L, low.violation)
            assertTrue("low: x <= 5 (penalty 1.5 per unit)" in toString())
        }
    }

    @Test
    fun `conditions can be added afterwards`() {
        cpOptimize {
            val x = intVar("x", 0..10)
            val on = boolVar("on")
            val soft = softly(1) { x ge 8 } onlyIf on
            x eq 2
            on eq 0
            solve()
            assertEquals(0L, soft.violation)
        }
    }

    @Test
    fun `tasks can be late at a cost`() {
        cpOptimize {
            val cut = interval("cut", start = 0..20, duration = 4)
            val weld = interval("weld", start = 0..20, duration = 3)
            noOverlap(cut, weld)
            val cutLate = softly(penalty = 1) { cut.end le 4 }
            val weldLate = softly(penalty = 10) { weld.end le 3 }
            solve()
            assertEquals(3L, cutLate.violation)
            assertEquals(0L, weldLate.violation)
        }
    }

    @Test
    fun `soft constraints should never cause a conflict`() {
        cpOptimize {
            val x = intVar("x", 0..10)
            val low = x le 3
            softly(1) { x ge 9 }
            val high = x ge 5
            assertFalse(solve().hasSolution)
            assertEquals(listOf(low, high), explainInfeasibility())
        }
    }

    @Test
    fun `unsuitable rules should be rejected without a trace`() {
        cpOptimize {
            val x = intVar("x", 0..10)
            val y = intVar("y", 0..10)
            val a = interval("a", start = 0..5, duration = 2)
            val b = interval("b", start = 0..5, duration = 2)
            val on = boolVar("on")
            val hard = x le 9
            val constraintsBefore = constraints
            val variablesBefore = variables
            assertThrows<IllegalArgumentException> { softly(1) { x ne 3 } }
            assertThrows<IllegalArgumentException> { softly(1) { noOverlap(a, b) } }
            assertThrows<IllegalArgumentException> { softly(1) { hard } }
            assertThrows<IllegalArgumentException> { softly(1) { x le 3 iff on } }
            assertThrows<IllegalArgumentException> { softly(1) { maxOf(x, y) ne 3 } }
            assertThrows<IllegalArgumentException> {
                softly(1) {
                    x le 3
                    x ge 2
                }
            }
            assertThrows<IllegalArgumentException> { softly(0) { x le 3 } }
            assertEquals(constraintsBefore, constraints)
            assertEquals(variablesBefore, variables)

            val soft = softly(1) { maxOf(x, y) ge 12 }
            solve()
            assertEquals(2L, soft.violation)
            assertThrows<IllegalStateException> { allSolutions() }
        }
    }
}

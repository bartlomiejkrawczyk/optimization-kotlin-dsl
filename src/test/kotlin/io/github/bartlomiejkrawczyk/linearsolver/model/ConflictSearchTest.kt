package io.github.bartlomiejkrawczyk.linearsolver.model

import com.google.ortools.linearsolver.MPSolver.ResultStatus
import io.github.bartlomiejkrawczyk.linearsolver.constraint.Constraint
import io.github.bartlomiejkrawczyk.linearsolver.optimize
import io.github.bartlomiejkrawczyk.linearsolver.solver.SolverType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.random.Random
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds

class ConflictSearchTest {

    private val solvers = listOf(SolverType.SCIP, SolverType.GLOP, SolverType.CBC, SolverType.SAT, SolverType.CLP)

    @Test
    fun `random conflicts should be found with few checks`() {
        val random = Random(7)
        val items = (0 until 100).toList()
        for (size in 1..5) repeat(50) {
            val conflict = items.shuffled(random).take(size).sorted()
            var checks = 0
            val found = findConflict(items) { part ->
                checks++
                part.containsAll(conflict)
            }
            assertEquals(conflict, found)
            if (size <= 2) assertTrue(checks < 40, "$checks checks for $conflict")
        }
    }

    @Test
    fun `one of several conflicts should be found`() {
        val conflicts = listOf(listOf(3, 40), listOf(40, 41, 42), listOf(7, 90))
        val found = findConflict((0 until 100).toList()) { part -> conflicts.any { part.containsAll(it) } }
        assertTrue(found in conflicts, "$found")
    }

    @Test
    fun `unsure checks should still give a conflict`() {
        val random = Random(3)
        repeat(100) {
            val found = findConflict((0 until 30).toList()) { part ->
                part.containsAll(listOf(4, 17, 25)) && random.nextBoolean()
            }
            assertTrue(found.containsAll(listOf(4, 17, 25)))
        }
    }

    @Test
    fun `conflicting constraints should be explained`() {
        for (type in solvers) {
            optimize {
                solver(type)
                val x = numVar("x", lowerBound = 0)
                val y = numVar("y", lowerBound = 0)
                repeat(25) { x + y le 100 + it }
                val low = "low" { x le 1 }
                repeat(25) { x - y ge -100 - it }
                val high = "high" { x ge 2 }
                max(x + y)
                assertEquals(listOf(low, high), explainInfeasibility(), "$type")
            }
        }
    }

    @Test
    fun `equal constraints and three-way conflicts should be explained`() {
        optimize {
            solver(SolverType.GLOP)
            val x = numVar("x", lowerBound = 0)
            val y = numVar("y", lowerBound = 0)
            val total = x + y ge 10
            val first = x le 4
            x le 4
            val second = y le 5
            val found = explainInfeasibility()
            assertEquals(listOf(total, first, second).toSet(), found.toSet())
            assertEquals(3, found.size)
        }
    }

    @Test
    fun `feasible and unbounded models should have no conflict`() {
        for (type in solvers) {
            optimize {
                solver(type)
                val x = numVar("x", lowerBound = 0)
                x ge 2
                max(x)
                assertEquals(emptyList<Constraint>(), explainInfeasibility(), "$type")
            }
        }
    }

    @Test
    fun `variable ranges should be part of conflicts`() {
        for (type in solvers) {
            optimize {
                solver(type)
                val x = numVar("x", lowerBound = 0, upperBound = 3)
                val high = x ge 5
                x le 9
                assertEquals(listOf(high), explainInfeasibility(), "$type")
            }
        }
    }

    @Test
    fun `conflicting ranges alone should be rejected`() {
        optimize {
            // No whole number lies in between.
            val x = intVar("x", lowerBound = 0.2, upperBound = 0.8)
            x le 5
            val error = assertThrows<IllegalStateException> { explainInfeasibility() }
            assertTrue("ranges" in error.message!!)
        }
    }

    @Test
    fun `integer conflicts should be explained`() {
        optimize {
            val x = intVar("x", lowerBound = 0, upperBound = 9)
            val odd = 2 * x eq 5
            x le 8
            assertEquals(listOf(odd), explainInfeasibility())
        }
    }

    @Test
    fun `rules that need SCIP should be explained`() {
        optimize {
            val x = numVar("x", lowerBound = 0, upperBound = 10)
            val y = numVar("y", lowerBound = 0, upperBound = 10)
            val on = boolVar("on")
            val active = on eq 1
            val conditional = x le 1 onlyIf on
            x le 9 onlyIf !on
            val product = x * y ge 40
            abs(x - y) le 10
            assertEquals(setOf(active, conditional, product), explainInfeasibility().toSet())
        }
        optimize {
            val x = numVar("x", lowerBound = -10, upperBound = 10)
            val far = abs(x) ge 8
            val near = x within -7..7
            // The definition of abs is part of the conflict, but not a rule of the user.
            assertEquals(listOf(far, near), explainInfeasibility())
        }
    }

    @Test
    fun `earlier results should stay readable`() {
        optimize {
            val x = numVar("x", lowerBound = 0, upperBound = 9)
            val goal = max(x)
            solve()
            val solver = solverInstance
            x ge 10
            assertEquals(1, explainInfeasibility().size)
            assertEquals(9.0, x.solutionValue, 1e-6)
            assertEquals(9.0, goal.value, 1e-6)
            assertEquals(ResultStatus.OPTIMAL, status)
            assertSame(solver, solverInstance)
        }
    }

    @Test
    fun `time limit should be respected`() {
        optimize {
            // More items than places, which is hard to disprove without knowing the trick.
            val places = List(14) { item -> List(13) { boolVar("item$item.place$it") } }
            for (item in places) item.sum() eq 1
            for (place in 0 until 13) places.map { it[place] }.sum() le 1
            timeLimit = 1.nanoseconds
            assertThrows<IllegalStateException> { explainInfeasibility() }
        }
        optimize {
            val x = numVar("x")
            val low = x le 1
            val high = x ge 2
            timeLimit = 30.seconds
            assertEquals(listOf(low, high), explainInfeasibility())
        }
    }

    /** Keeps the example in README.md correct. */
    @Test
    fun `readme example should work`() {
        optimize {
            val trucks = intVar("trucks", lowerBound = 0)
            "budget" { 3 * trucks le 10 }
            "demand" { trucks ge 4 }
            "parking" { trucks le 20 }
            min(trucks)

            assertTrue(!solve().hasSolution)
            assertEquals(listOf("budget: 3 trucks <= 10", "demand: trucks >= 4"), explainInfeasibility().map { "$it" })
        }
    }
}

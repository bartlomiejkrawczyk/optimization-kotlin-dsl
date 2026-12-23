package io.github.bartlomiejkrawczyk.linearsolver

import com.google.ortools.linearsolver.MPSolver.ResultStatus
import io.github.bartlomiejkrawczyk.linearsolver.expression.NumericVariable
import io.github.bartlomiejkrawczyk.linearsolver.expression.VariableName
import io.github.bartlomiejkrawczyk.linearsolver.model.SolverConfigurationBuilder
import io.github.bartlomiejkrawczyk.linearsolver.objective.Goal
import io.github.bartlomiejkrawczyk.linearsolver.solver.SolverType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

class QuadraticProgrammingTest {

    private val delta = 1e-3

    @Test
    fun `convex objective should reach its minimum`() {
        // (x - 3)^2 + (y - 1)^2 on x + y <= 2
        optimize {
            val x = numVar("x", lowerBound = 0)
            val y = numVar("y", lowerBound = 0)
            x + y le 2
            val goal = min((x - 3) * (x - 3) + (y - 1) * (y - 1))
            val solution = solve()

            assertEquals(ResultStatus.OPTIMAL, solution.status)
            assertEquals(2.0, solution.objectiveValue, delta)
            assertEquals(2.0, goal.value, delta)
            assertEquals(2.0, goal.bestBound, delta)
            assertEquals(2.0, x.solutionValue, delta)
            assertEquals(0.0, y.solutionValue, delta)
            assertTrue("Status: OPTIMAL" in solution.toString())
        }
    }

    @Test
    fun `integer variables should stay whole`() {
        optimize {
            val x = intVar("x", lowerBound = 0, upperBound = 10)
            x ge 0
            min(x * x - 2.8 * x)
            assertEquals(1.0 - 2.8, solve().objectiveValue, delta)
            assertEquals(1, x.integerValue)
        }
    }

    @Test
    fun `non-convex objective should reach its global maximum`() {
        // Climbing from 0 would stop at 0, but 3 is better.
        val solution = solve {
            val x = numVar("x", lowerBound = 0, upperBound = 3)
            x ge 0
            max(x * x - x)
        }
        assertEquals(6.0, solution.objectiveValue, delta)
    }

    @Test
    fun `every relation should work in blocks and directly`() {
        fun smallestSum(rule: SolverConfigurationBuilder.(NumericVariable, NumericVariable) -> Unit) = solve {
            val x = numVar("x", lowerBound = 0, upperBound = 100)
            val y = numVar("y", lowerBound = 0, upperBound = 100)
            rule(x, y)
            min(x + y)
        }.objectiveValue

        assertEquals(8.0, smallestSum { x, y -> x * y ge 16 }, delta)
        assertEquals(8.0, smallestSum { x, y -> x * y eq 16 }, delta)
        assertEquals(8.0, smallestSum { x, y -> 16 le x * y }, delta)
        assertEquals(8.0, smallestSum { x, y -> 16 eq x * y }, delta)
        assertEquals(8.0, smallestSum { x, y -> constraint { x * y ge 16 } }, delta)
        assertEquals(8.0, smallestSum { x, y -> "area" { 16 le x * y } }, delta)
        // Linear terms and constants on both sides: x * y - x >= 16 - x
        assertEquals(8.0, smallestSum { x, y -> x * y - x + 1 ge 17 - x }, delta)
        assertEquals(0.0, smallestSum { x, y -> x * y le 16 }, delta)
        assertEquals(0.0, smallestSum { x, y -> 16 ge x * y }, delta)
    }

    @Test
    fun `quadratic and linear constraints should hold together`() {
        val solution = solve {
            val x = numVar("x", lowerBound = 0)
            val y = numVar("y", lowerBound = 0)
            "circle" { x * x + y * y le 25 }
            "line" { x le 3 }
            max(x + 2 * y)
        }
        // The best point of the circle alone is (2.236, 4.472), which the line allows.
        assertEquals(sqrt(125.0), solution.objectiveValue, delta)
        assertEquals(2.236, solution["x"].solutionValue, 0.01)
    }

    @Test
    fun `objective forms should be equivalent`() {
        fun value(objective: SolverConfigurationBuilder.(NumericVariable) -> Unit) = solve {
            val x = numVar("x", upperBound = 5)
            x ge 2
            objective(x)
        }.objectiveValue
        assertEquals(4.0, value { x -> min(x * x) }, delta)
        assertEquals(4.0, value { x -> min { x * x } }, delta)
        assertEquals(4.0, value { x -> x * x to Goal.MIN }, delta)
        assertEquals(4.0, value { x -> objective { min(x * x) } }, delta)
        assertEquals(4.0, value { x -> objective { x * x to Goal.MIN } }, delta)
        assertEquals(25.0, value { x -> max { x * x } }, delta)
        assertEquals(25.0, value { x -> objective { max(x * x) } }, delta)
    }

    @Test
    fun `infeasible model should have no values`() {
        optimize {
            val x = numVar("x", lowerBound = 0, upperBound = 1)
            x * x ge 4
            min(x)
            val solution = solve()
            assertEquals(ResultStatus.INFEASIBLE, solution.status)
            assertThrows<IllegalStateException> { solution.objectiveValue }
            assertThrows<IllegalStateException> { x.solutionValue }
        }
    }

    @Test
    fun `unbounded model should be reported as unbounded`() {
        for (goal in Goal.entries) {
            val solution = solve {
                val x = numVar("x", lowerBound = 0)
                x ge 0
                (if (goal == Goal.MAX) x * x else -(x * x)) to goal
            }
            assertEquals(ResultStatus.UNBOUNDED, solution.status)
            assertFalse(solution.hasSolution)
        }
    }

    @Test
    fun `other solvers should be rejected`() {
        for (type in listOf(SolverType.GLOP, SolverType.CBC, SolverType.SAT, SolverType.CLP)) {
            val error = assertThrows<IllegalStateException> {
                solve {
                    solver(type)
                    val x = numVar("x", upperBound = 1)
                    x ge 0
                    max(x * x)
                }
            }
            assertTrue("SCIP" in error.message!!)
        }
        val solution = solve {
            solver(SolverType.SCIP)
            val x = numVar("x", upperBound = 2)
            x ge 0
            max(x * x)
        }
        assertEquals(4.0, solution.objectiveValue, delta)
    }

    @Test
    fun `rejected model should have no values`() {
        optimize {
            solver(SolverType.GLOP)
            val x = numVar("x", upperBound = 1)
            x ge 0
            max(x * x)
            assertThrows<IllegalStateException> { solve() }
            assertThrows<IllegalStateException> { x.solutionValue }
        }
    }

    @Test
    fun `products that cancel out should leave a linear model`() {
        val solution = solve {
            solver(SolverType.GLOP)
            val x = numVar("x")
            val y = numVar("y", upperBound = 1)
            x * y + x le y * x + 3
            max(x + y + 0 * (x * x))
        }
        assertEquals(4.0, solution.objectiveValue, delta)
    }

    @Test
    fun `quadratic parts should never be left out silently`() {
        optimize {
            val x = numVar("x", lowerBound = 0, upperBound = 3)
            val limit = x * x le 4
            val slack = x le 5
            max(x)
            assertTrue("solve()" in assertThrows<IllegalStateException> { build() }.message!!)
            val solution = solve()
            assertEquals(2.0, solution.objectiveValue, delta)
            assertThrows<UnsupportedOperationException> { solution.exportModelAsLpFormat() }
            assertThrows<IllegalStateException> { limit.dualValue }
            assertThrows<IllegalStateException> { slack.dualValue }
        }
    }

    @Test
    fun `undeclared variables should be rejected in products`() {
        val unknown = NumericVariable(VariableName("unknown"))
        val inConstraint = assertThrows<IllegalStateException> {
            solve {
                val x = numVar("x")
                x * unknown le 1
                max(x)
            }
        }
        assertTrue("unknown" in inConstraint.message!!)
        val inObjective = assertThrows<IllegalStateException> {
            solve {
                val x = numVar("x")
                x le 1
                max(x * unknown)
            }
        }
        assertTrue("unknown" in inObjective.message!!)
    }

    /** Cannot be solved to optimality quickly, and has the solution 0. */
    private fun SolverConfigurationBuilder.hardModel(size: Int) {
        val random = Random(1)
        val items = List(size) { numVar("item$it", lowerBound = 0, upperBound = 1) }
        items.sum() ge 1
        max(items.flatMap { a -> items.map { b -> random.nextInt(-50, 51) * (a * b) } }.sum())
    }

    @Test
    fun `time limit should end the search`() {
        optimize {
            hardModel(60)
            timeLimit = 1.seconds
            val (solution, elapsed) = measureTimedValue { solve() }
            assertEquals(ResultStatus.FEASIBLE, solution.status)
            assertTrue(elapsed < 10.seconds, "took $elapsed")

            timeLimit = 1.nanoseconds
            assertFalse(solve().optimal)
        }
    }

    @Test
    fun `relative gap should accept a solution close to the bound`() {
        optimize {
            hardModel(14)
            timeLimit = 30.seconds
            val exact = solve()
            assertEquals(ResultStatus.OPTIMAL, exact.status)

            relativeGap = 1.0
            numThreads = 2
            val rough = solve()
            assertTrue(rough.hasSolution)
            assertTrue(rough.config.objective.bestBound() > rough.objectiveValue + 1)
            assertTrue(rough.config.objective.bestBound() <= rough.objectiveValue * 2 + 1)
        }
    }

    /** Keeps the example in README.md correct. */
    @Test
    fun `readme example should work`() {
        val solution = solve {
            val width = numVar("width", lowerBound = 0)
            val height = numVar("height", lowerBound = 0)

            "area" { width * height ge 16 }
            min(2 * width + 2 * height)
        }
        assertTrue(solution.hasSolution)
        assertEquals(16.0, solution.objectiveValue, delta)
    }
}

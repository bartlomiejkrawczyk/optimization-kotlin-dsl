package io.github.bartlomiejkrawczyk.linearsolver.objective

import com.google.ortools.linearsolver.MPSolver.ResultStatus
import io.github.bartlomiejkrawczyk.linearsolver.optimize
import io.github.bartlomiejkrawczyk.linearsolver.solver.SolverType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

class RankedGoalsTest {

    private val delta = 1e-3
    private val solvers = listOf(SolverType.SCIP, SolverType.GLOP, SolverType.CBC, SolverType.SAT, SolverType.CLP)

    private fun assertGoals(expected: List<Double>, solution: Solution, message: String = "") {
        assertEquals(ResultStatus.OPTIMAL, solution.status, message)
        assertEquals(expected.size, solution.goalValues.size, message)
        expected.zip(solution.goalValues).forEach { (a, b) -> assertEquals(a, b, delta, message) }
        assertEquals(expected.first(), solution.objectiveValue, delta, message)
    }

    @Test
    fun `order and allowed loss should decide`() {
        for (type in solvers) {
            optimize {
                solver(type)
                val express = numVar("express", lowerBound = 0, upperBound = 10)
                val cost = 3 * express + 50
                val lateness = 20 - 2 * express

                rankedGoals {
                    min(cost)
                    min(lateness)
                }
                assertGoals(listOf(50.0, 20.0), solve(), "$type")
                rankedGoals {
                    min(lateness)
                    min(cost)
                }
                assertGoals(listOf(0.0, 80.0), solve(), "$type")
                rankedGoals {
                    min(cost, allowedLoss = 6)
                    min(lateness)
                }
                assertGoals(listOf(56.0, 16.0), solve(), "$type")
                rankedGoals {
                    max(express, allowedLoss = 4)
                    min(cost)
                }
                assertGoals(listOf(6.0, 68.0), solve(), "$type")
            }
        }
    }

    @Test
    fun `three goals should each keep the earlier ones`() {
        for (type in solvers) {
            optimize {
                solver(type)
                val x = numVar("x", lowerBound = 0, upperBound = 10)
                val y = numVar("y", lowerBound = 0, upperBound = 10)
                val z = numVar("z", lowerBound = 0, upperBound = 10)
                x + y + z le 15
                rankedGoals {
                    max(x + y)
                    max(y)
                    max(z)
                }
                val solution = solve()
                assertGoals(listOf(15.0, 10.0, 0.0), solution, "$type")
                assertEquals(5.0, x.solutionValue, delta)
                assertEquals(15.0, solution.bestBound, delta)
                assertEquals(1, solution.config.constraints.size)
                assertTrue("max: x + y" in solution.toString().replace("(num) ", ""), "$solution")
            }
        }
    }

    @Test
    fun `quadratic goals should be ranked`() {
        optimize {
            val x = numVar("x", lowerBound = 0, upperBound = 10)
            val y = numVar("y", lowerBound = 0, upperBound = 10)
            rankedGoals {
                min((x - 3) * (x - 3), allowedLoss = 4)
                max(x + y)
            }
            assertGoals(listOf(4.0, 15.0), solve())
        }
    }

    @Test
    fun `soft constraints should count in the first goal only`() {
        for (type in solvers) {
            optimize {
                solver(type)
                val x = numVar("x", lowerBound = 0, upperBound = 10)
                val y = numVar("y", lowerBound = 0, upperBound = 10)
                val soft = softly(penalty = 2) { x le 4 }
                rankedGoals {
                    min(1 * y, allowedLoss = 6)
                    max(x)
                }
                // x may exceed 4 by 3, which uses up the allowed loss.
                assertGoals(listOf(6.0, 7.0), solve(), "$type")
                assertEquals(3.0, soft.violation, delta)

                // Nothing pushes the violation down in the second goal, but it must still be the real one.
                rankedGoals {
                    min(1 * y, allowedLoss = 6)
                    min(x)
                }
                val solution = solve()
                assertEquals(0.0, soft.violation, delta, "$type")
                assertEquals(solution["y"], solution.goalValues[0], delta, "$type")

                rankedGoals {
                    max(1 * y, allowedLoss = 6)
                    max(x)
                }
                assertGoals(listOf(4.0, 7.0), solve(), "$type")
            }
        }
    }

    @Test
    fun `single goals should equal a plain objective and replace each other`() {
        optimize {
            val x = numVar("x", lowerBound = 1, upperBound = 10)
            rankedGoals { max(2 * x) }
            assertGoals(listOf(20.0), solve())
            assertEquals(null, objective)
            assertNotNull(build())

            min(x)
            assertGoals(listOf(1.0), solve())
            rankedGoals {
                max(x)
                min(x)
            }
            assertGoals(listOf(10.0, 10.0), solve())
            assertThrows<IllegalStateException> { build() }

            objective = null
            val solution = solve()
            assertEquals(emptyList<Double>(), solution.goalValues)
            assertThrows<IllegalStateException> { solution.objectiveValue }
        }
    }

    @Test
    fun `invalid goals should be rejected`() {
        optimize {
            val x = numVar("x", lowerBound = 1, upperBound = 10)
            max(x)
            assertThrows<IllegalArgumentException> { rankedGoals { } }
            for (loss in listOf(-1, Double.NaN, Double.POSITIVE_INFINITY)) {
                assertThrows<IllegalArgumentException> { rankedGoals { min(x, allowedLoss = loss) } }
            }
            // The rejected goals changed nothing.
            assertGoals(listOf(10.0), solve())
        }
    }

    @Test
    fun `models without a solution should be reported`() {
        for (type in solvers) {
            optimize {
                solver(type)
                val x = numVar("x", lowerBound = 0, upperBound = 10)
                x ge 11
                rankedGoals {
                    min(x)
                    max(x)
                }
                val solution = solve()
                assertFalse(solution.hasSolution)
                assertThrows<IllegalStateException> { solution.goalValues }
                assertThrows<IllegalStateException> { x.solutionValue }
                assertEquals(1, explainInfeasibility().size)
            }
        }
    }

    @Test
    fun `unbounded later goals should not look solved`() {
        // SAT throws for unbounded models.
        for (type in solvers - SolverType.SAT) {
            optimize {
                solver(type)
                val x = numVar("x", lowerBound = 0, upperBound = 10)
                val y = numVar("y", lowerBound = 0)
                x + y ge 1
                rankedGoals {
                    min(x)
                    max(y)
                }
                assertEquals(ResultStatus.UNBOUNDED, solve().status, "$type")
            }
        }
    }

    @Test
    fun `time limit should cover all goals`() {
        optimize {
            timeLimit = 1.seconds
            val random = Random(5)
            val first = boolVar("first")
            val items = List(50) { boolVar("item$it") }
            val misses = List(6) { row ->
                val weights = items.map { random.nextInt(100) }
                val miss = numVar("miss$row", lowerBound = 0)
                val difference = items.zip(weights) { item, weight -> weight * item }.sum() - weights.sum() / 2
                difference le miss
                difference ge -1 * miss
                miss
            }
            rankedGoals {
                max(first)
                min(misses.sum())
            }
            val solution = solve()
            assertEquals(ResultStatus.FEASIBLE, solution.status)
            assertEquals(1.0, solution.goalValues[0], delta)
            assertEquals(solution.value(misses.sum()), solution.goalValues[1], delta)
        }
    }

    /** Keeps the example in README.md correct. */
    @Test
    fun `readme example should work`() {
        optimize {
            val express = intVar("express", lowerBound = 0, upperBound = 10)
            val cost = 200 + 30 * express
            val lateness = 40 - 4 * express

            rankedGoals {
                min(cost, allowedLoss = 100) // spend at most 100 more than necessary
                min(lateness)                // to be as early as possible
            }
            assertGoals(listOf(290.0, 28.0), solve())
        }
    }
}

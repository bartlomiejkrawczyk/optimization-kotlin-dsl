package io.github.bartlomiejkrawczyk.linearsolver.cp

import com.google.ortools.sat.CpSolverStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

class CpRankedGoalsTest {

    @Test
    fun `ranked goals should match brute force`() {
        val random = Random(11)
        repeat(60) {
            val weights = List(3) { List(3) { random.nextInt(-4, 5) } }
            val losses = List(3) { random.nextInt(0, 4) }
            val maximize = List(3) { random.nextBoolean() }
            fun goal(index: Int, point: List<Int>) = weights[index].zip(point) { a, b -> a * b }.sum()

            val points = (0..4).flatMap { a -> (0..4).flatMap { b -> (0..4).map { c -> listOf(a, b, c) } } }
            var allowed = points.filter { it.sum() <= 7 }
            for (index in 0..2) {
                val sign = if (maximize[index]) -1 else 1
                val best = allowed.minOf { sign * goal(index, it) }
                val loss = if (index < 2) losses[index] else 0
                allowed = allowed.filter { sign * goal(index, it) <= best + loss }
            }

            cpOptimize {
                val variables = List(3) { intVar("v$it", 0..4) }
                variables.sum() le 7
                rankedGoals {
                    for (index in 0..2) {
                        val expression = weights[index].zip(variables) { a, b -> a * b }.sum()
                        if (maximize[index]) max(expression, losses[index]) else min(expression, losses[index])
                    }
                }
                val solution = solve()
                val point = variables.map { it.solutionValue.toInt() }
                assertTrue(solution.optimal)
                assertTrue(point in allowed, "$point not in $allowed")
                (0..2).forEach { assertEquals(goal(it, point).toDouble(), solution.goalValues[it], 1e-9) }
                assertEquals(solution.goalValues[0], solution.objectiveValue)
            }
        }
    }

    @Test
    fun `soft constraints should count in the first goal only`() {
        cpOptimize {
            val x = intVar("x", 0..10)
            val y = intVar("y", 0..10)
            val soft = softly(penalty = 2) { x le 4 }
            rankedGoals {
                min(1 * y, allowedLoss = 6)
                max(x)
            }
            assertEquals(listOf(6.0, 7.0), solve().goalValues)
            assertEquals(3L, soft.violation)

            // Nothing pushes the violation down in the second goal, but it must still be the real one.
            rankedGoals {
                min(1 * y, allowedLoss = 6)
                min(x)
            }
            onSolution { solution ->
                val expected = solution["y"] + 2 * maxOf(0, solution["x"] - 4)
                assertEquals(expected.toDouble(), solution.objectiveValue)
            }
            val solution = solve()
            assertEquals(0L, soft.violation)
            assertEquals(solution["y"].toDouble(), solution.goalValues[0])
        }
    }

    /** The solver often returns the real violation anyway, so this does not rely on it. */
    @Test
    fun `too large violations should be lowered to the real ones`() {
        cpOptimize {
            val x = intVar("x", 0..10)
            val on = boolVar("on")
            val soft = softly(penalty = 1) { x within 3..5 onlyIf on }
            val (above, below) = soft.violations
            fun tightened(value: Long, active: Long): List<Long> {
                val values = mutableMapOf(x.name to value, on.name to active, above.name to 5L, below.name to 3L)
                soft.tighten(values)
                return listOf(values.getValue(above.name), values.getValue(below.name))
            }
            assertEquals(listOf(2L, 0L), tightened(value = 7, active = 1))
            assertEquals(listOf(0L, 2L), tightened(value = 1, active = 1))
            assertEquals(listOf(0L, 0L), tightened(value = 4, active = 1))
            assertEquals(listOf(0L, 0L), tightened(value = 7, active = 0))
        }
    }

    @Test
    fun `fractions should be allowed in the last goal only`() {
        cpOptimize {
            val x = intVar("x", 0..10)
            max(x)
            assertThrows<IllegalArgumentException> {
                rankedGoals {
                    min(0.5 * x)
                    max(x)
                }
            }
            assertThrows<IllegalArgumentException> { rankedGoals { min(x, allowedLoss = 0.5) } }
            assertThrows<IllegalArgumentException> { rankedGoals { min(x, allowedLoss = -1) } }
            assertThrows<IllegalArgumentException> { rankedGoals { } }
            assertEquals(listOf(10.0), solve().goalValues)

            rankedGoals {
                min(x, allowedLoss = 3)
                max(0.5 * x)
            }
            assertEquals(listOf(3.0, 1.5), solve().goalValues)
            assertThrows<IllegalStateException> { build() }
            assertThrows<IllegalStateException> { allSolutions() }

            softly(penalty = 0.5) { x ge 9 }
            assertThrows<IllegalArgumentException> { solve() }
        }
    }

    @Test
    fun `goals should replace each other`() {
        cpOptimize {
            val x = intVar("x", 1..10)
            rankedGoals {
                max(x)
                min(x)
            }
            x hint 4
            assertEquals(listOf(10.0, 10.0), solve().goalValues)
            assertTrue("Ranked goals" in toString())
            min(x)
            assertEquals(listOf(1.0), solve().goalValues)
        }
        cpOptimize {
            intVar("x", 1..10)
            assertEquals(emptyList<Double>(), solve().goalValues)
        }
    }

    @Test
    fun `infeasible models should be reported`() {
        cpOptimize {
            val x = intVar("x", 1..10)
            x ge 11
            rankedGoals {
                max(x)
                min(x)
            }
            val solution = solve()
            assertEquals(CpSolverStatus.INFEASIBLE, solution.status)
            assertFalse(solution.hasSolution)
            assertThrows<IllegalStateException> { solution.goalValues }
        }
    }

    @Test
    fun `stopping should skip the remaining goals`() {
        cpOptimize {
            val x = intVar("x", 0..10)
            rankedGoals {
                min(x, allowedLoss = 10)
                max(x)
            }
            var calls = 0
            onSolution {
                calls++
                stop()
            }
            val solution = solve()
            assertEquals(CpSolverStatus.FEASIBLE, solution.status)
            assertTrue(calls > 0)
        }
    }

    @Test
    fun `time limit should cover all goals`() {
        cpOptimize {
            timeLimit = 1.seconds
            numThreads = 2
            val random = Random(5)
            val first = boolVar("first")
            val items = List(60) { boolVar("item$it") }
            val misses = List(7) {
                val weights = items.map { random.nextInt(1000) }
                abs(items.zip(weights) { item, weight -> weight * item }.sum() - weights.sum() / 2)
            }
            rankedGoals {
                max(first)
                min(misses.sum())
            }
            val solution = solve()
            assertEquals(CpSolverStatus.FEASIBLE, solution.status)
            assertEquals(1.0, solution.goalValues[0])
            assertEquals(solution.value(misses.sum()), solution.goalValues[1])
        }
    }
}

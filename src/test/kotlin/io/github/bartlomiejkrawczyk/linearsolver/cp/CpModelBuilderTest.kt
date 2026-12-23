package io.github.bartlomiejkrawczyk.linearsolver.cp

import com.google.ortools.sat.CpSolverStatus
import com.google.ortools.sat.DecisionStrategyProto.DomainReductionStrategy
import com.google.ortools.sat.SatParameters
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.random.Random
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class CpModelBuilderTest {

    // --- objective and results ---

    @Test
    fun `objective should support fractions and constants`() {
        val solution = cpSolve {
            val x = intVar("x", 0..10)
            val y = intVar("y", 0..10)
            x + y le 7
            max(1.5 * x + 0.25 * y + 2)
        }
        assertTrue(solution.optimal)
        assertEquals(7L, solution["x"])
        assertEquals(12.5, solution.objectiveValue, 1e-6)
        assertEquals(12.5, solution.bestBound, 1e-6)
    }

    @Test
    fun `whole objective should include its constant and the last one should win`() {
        val solution = cpSolve {
            val x = intVar("x", 2..10)
            max(x)
            min(3 * x + 5)
        }
        assertEquals(11.0, solution.objectiveValue)
    }

    @Test
    fun `constant objective should be allowed`() {
        for (constant in listOf(2.0, 2.5)) {
            assertEquals(constant, cpSolve { min(0 * intVar("x", 0..1) + constant) }.objectiveValue)
        }
    }

    @Test
    fun `values should be readable from variables and expressions`() {
        cpOptimize {
            val x = intVar("x", 0..5)
            val flag = boolVar("flag")
            x ge 4
            flag eq 1
            min(x)
            val solution = solve()
            assertEquals(4L, x.solutionValue)
            assertTrue(flag.booleanValue)
            assertFalse((!flag).booleanValue)
            assertEquals(9.5, solution.value(2 * x + flag + 0.5))
            assertThrows<IllegalArgumentException> { solution["missing"] }
        }
    }

    @Test
    fun `model without objective should return any solution`() {
        val solution = cpSolve { intVar("x", 3..3) }
        assertEquals(3L, solution["x"])
        assertThrows<IllegalStateException> { solution.objectiveValue }
    }

    @Test
    fun `infeasible model should have no values`() {
        cpOptimize {
            val x = intVar("x", 0..5)
            max(x)
            assertThrows<IllegalStateException> { x.solutionValue }
            solve()
            assertEquals(5L, x.solutionValue)

            x ge 6
            val solution = solve()
            assertEquals(CpSolverStatus.INFEASIBLE, solution.status)
            assertFalse(solution.hasSolution)
            assertThrows<IllegalStateException> { solution["x"] }
            assertThrows<IllegalStateException> { solution.objectiveValue }
            assertThrows<IllegalStateException> { x.solutionValue }
            assertTrue("INFEASIBLE" in solution.toString())
        }
    }

    @Test
    fun `constraints without variables should be evaluated`() {
        assertEquals(CpSolverStatus.INFEASIBLE, cpSolve { 0 * intVar("x", 0..1) + 3 le 2 }.status)
        assertEquals(CpSolverStatus.OPTIMAL, cpSolve { 0 * intVar("x", 0..1) + 2 le 3 }.status)
    }

    // --- names ---

    @Test
    fun `names should be unique`() {
        cpOptimize {
            intVar("x", 0..1)
            assertThrows<IllegalArgumentException> { boolVar("x") }
            assertEquals(3, listOf(intVar(range = 0..1), boolVar(), boolVar()).map { it.name }.toSet().size)
        }
    }

    @Test
    fun `named block should keep and name every constraint`() {
        val model = cpOptimize {
            val x = intVar("x", 0..9)
            "limits" {
                x ge 2
                x le 5
            }
            x ne 3
            build()
        }
        assertEquals(listOf("limits", "limits", ""), model.model().constraintsList.map { it.name })
    }

    @Test
    fun `tensors should be named by their keys`() {
        cpOptimize {
            val grid = tensorBoolVar(listOf(listOf("a", "b"), listOf("c")), namePrefix = "g")
            val row = vectorIntVar(listOf(1, 2), 0..4, namePrefix = "r")
            val flags = vectorBoolVar(listOf(1, 2), namePrefix = "f")
            val cube = tensorIntVar(listOf(listOf(1), listOf(2)), 0..4, namePrefix = "c")
            assertEquals("g_b_c", grid["b", "c"].name.value)
            assertEquals("f_2", flags[2].name.value)
            max(row[1] + cube[1, 2])
            assertEquals(8.0, solve().objectiveValue)
        }
    }

    // --- validation ---

    @Test
    fun `numbers that are not exactly representable should be rejected in constraints`() {
        cpOptimize {
            val x = intVar("x", 0..5)
            val limit = 1L shl 53
            for (bad in listOf<() -> Unit>(
                { x / 2 le 1 },
                { x le 1.5 },
                { x le Double.NaN },
                { x le Double.POSITIVE_INFINITY },
                { x le limit + 1 },
                { limit + 1 ge x },
                { maxOf(x / 2, x) },
                { allDifferent(x, x + 0.5) },
            )) {
                assertThrows<IllegalArgumentException> { bad() }
            }
            assertTrue(constraints.isEmpty())
            x le limit
            assertTrue(solve().optimal)
        }
    }

    @Test
    fun `invalid objective numbers should be rejected`() {
        cpOptimize {
            val x = intVar("x", 0..5)
            assertThrows<IllegalArgumentException> { min(x * Double.NaN) }
        }
    }

    @Test
    fun `empty ranges and operand lists should be rejected`() {
        cpOptimize {
            assertThrows<IllegalArgumentException> { intVar("x", 3..2) }
            assertThrows<IllegalArgumentException> { maxOf(emptyList()) }
            assertThrows<IllegalArgumentException> { product(emptyList()) }
        }
    }

    @Test
    fun `overflowing derived values should be rejected`() {
        cpOptimize {
            val x = intVar("x", 0L..(1L shl 40))
            assertThrows<IllegalArgumentException> { product(x, x) }
        }
    }

    @Test
    fun `undeclared variables should be rejected`() {
        val foreign = cpOptimize { boolVar("typo") }
        for (model in listOf<CpModelBuilder.() -> Unit>(
            { intVar("x", 0..1) + foreign le 1 },
            { max(foreign) },
            { boolVar("b") implies foreign },
            { intVar("x", 0..1) le 0 onlyIf foreign },
            { foreign hint true },
        )) {
            val error = assertThrows<IllegalStateException> { cpSolve { model() } }
            assertTrue("typo" in error.message!!)
        }
    }

    @Test
    fun `invalid models should report the reason`() {
        val error = assertThrows<IllegalStateException> { cpSolve { intVar("x", Long.MIN_VALUE..Long.MAX_VALUE) } }
        assertTrue(error.message!!.contains("invalid", ignoreCase = true), error.message)
    }

    // --- search control ---

    @Test
    fun `last hint should win and be used`() {
        val solution = cpSolve {
            numThreads = 1
            val x = intVar("x", 0..100)
            val flag = boolVar("flag")
            x hint 5
            x hint 42L
            flag hint true
            parameters { fixVariablesToTheirHintedValue = true }
        }
        assertEquals(42L, solution["x"])
        assertEquals(1L, solution["flag"])
    }

    /** Starts from a hinted worst solution, so that several improvements are found. */
    private fun CpModelBuilder.slowlyImproving(): CpIntVar {
        numThreads = 1
        val x = intVar("x", 0..100)
        x hint 0
        max(x)
        return x
    }

    @Test
    fun `improving solutions should be reported and allow stopping`() {
        val seen = mutableListOf<Double>()
        val solution = cpSolve {
            val x = slowlyImproving()
            onSolution { solution ->
                assertEquals(solution.objectiveValue, solution.value(x))
                seen += solution.objectiveValue
                stop()
            }
        }
        assertEquals(1, seen.size)
        assertTrue(solution.hasSolution)
        assertEquals(seen.last(), solution.objectiveValue)
    }

    @Test
    fun `exception in the callback should be rethrown from solve`() {
        val error = assertThrows<UnsupportedOperationException> {
            cpSolve {
                slowlyImproving()
                onSolution { throw UnsupportedOperationException("from callback") }
            }
        }
        assertEquals("from callback", error.message)
    }

    @Test
    fun `time limit should end a hard search`() {
        // Pigeonhole with plain disequalities: infeasible, but hard to prove.
        val solution = cpSolve {
            numThreads = 1
            timeLimit = 300.milliseconds
            parameters { cpModelPresolve = false; symmetryLevel = 0; linearizationLevel = 0 }
            val holes = List(13) { intVar("h$it", 1..12) }
            for (i in holes.indices) for (j in 0 until i) holes[i] ne holes[j]
        }
        assertEquals(CpSolverStatus.UNKNOWN, solution.status)
        assertFalse(solution.hasSolution)
    }

    @Test
    fun `invalid search settings should be rejected`() {
        cpOptimize {
            assertThrows<IllegalArgumentException> { timeLimit = 0.seconds }
            assertThrows<IllegalArgumentException> { numThreads = 0 }
        }
    }

    @Test
    fun `builder should print the model`() {
        val text = cpOptimize {
            val x = intVar("x", 0..4)
            val b = boolVar("b")
            "cap" { x le 3 onlyIf !b }
            max(x)
            toString()
        }
        for (part in listOf("max: x", "0 <= x <= 4", "(bool) b", "cap: x <= 3 only if !b")) {
            assertTrue(part in text, "Missing '$part' in:\n$text")
        }
    }

    @Test
    fun `variables can be limited to certain values`() {
        cpOptimize {
            val x = intVar("x", values = listOf(7, 1, 3, 3))
            x le 6
            max(x)
            solve()
            assertEquals(3L, x.solutionValue)
            assertTrue("x in [1, 3, 7]" in toString())
            assertThrows<IllegalArgumentException> { intVar("y", values = emptyList()) }
        }
    }

    @Test
    fun `invalid operands should be rejected`() {
        cpOptimize {
            val x = intVar("x", 0..5)
            for (bad in listOf<() -> Unit>(
                { quotient(x, x) },
                { quotient(x, 0) },
                { remainder(x, x - 9) },
                { remainder(x, -2) },
                { element(x, emptyList<Int>()) },
                { x oneOf listOf(1.5) },
                { allowedCombinations(listOf(x), listOf(listOf(1, 2))) },
                { inverse(listOf(x), emptyList()) },
                { automaton(listOf(x), 0, setOf(0)) { transition(0, 1, 0); transition(0, 1, 2) } },
                { relativeGap = -0.1 },
            )) {
                assertThrows<IllegalArgumentException> { bad() }
            }
            assertThrows<IllegalStateException> { x le 1 iff boolVar() iff boolVar() }
        }
    }

    // --- explanations ---

    @Test
    fun `explanation should contain only conflicting constraints`() {
        cpOptimize {
            val a = interval("a", 0..100, 5)
            val b = interval("b", 0..100, 2..4)
            val latest = maxOf(a.end, b.end)
            b.start ge 1
            val order = b.start ge a.end
            a.start le 90
            val deadline = "deadline" { latest le 6 }
            noOverlap(a, b)
            max(a.start)
            assertFalse(solve().hasSolution)
            assertEquals(listOf(order, deadline), explainInfeasibility())
            assertEquals("deadline: $latest <= 6", deadline.toString())
        }
    }

    @Test
    fun `explanation should respect conditions and cover every kind of constraint`() {
        cpOptimize {
            val flag = boolVar("flag")
            val x = intVar("x", 0..2)
            val y = intVar("y", 0..2)
            x + y ge 1 onlyIf flag
            val same = x eq y onlyIf flag
            val on = flag eq 1
            val different = allDifferent(x, y)
            assertEquals(setOf(same, on, different), explainInfeasibility().toSet())
        }
    }

    @Test
    fun `explanation should be empty for a solvable model`() {
        cpOptimize {
            intVar("x", 0..5) le 3
            assertEquals(emptyList<CpConstraint>(), explainInfeasibility())
        }
    }

    @Test
    fun `explanations of random models should be real and minimal conflicts`() {
        val random = Random(7)
        val domain = 0..3
        val points = domain.flatMap { x -> domain.flatMap { y -> domain.map { z -> listOf(x, y, z) } } }
        var explained = 0
        repeat(150) { round ->
            // Rules of the form a*x + b*y + c*z <= limit
            val rules = List(8) { List(3) { random.nextInt(-3, 4) } to random.nextInt(-6, 7) }
            fun solvable(subset: List<Int>) = points.any { point ->
                subset.all { i -> rules[i].first.zip(point).sumOf { (a, v) -> a * v } <= rules[i].second }
            }
            cpOptimize {
                numThreads = 1
                val variables = listOf("x", "y", "z").map { intVar(it, domain) }
                val registered = rules.map { (factors, limit) ->
                    factors.zip(variables).map { (a, v) -> a * v }.sum() le limit
                }
                val conflict = explainInfeasibility().map { registered.indexOf(it) }
                assertEquals(solvable(rules.indices.toList()), conflict.isEmpty(), "round $round")
                if (conflict.isNotEmpty()) {
                    explained++
                    assertFalse(solvable(conflict), "round $round: $conflict is not a conflict")
                    for (i in conflict) assertTrue(solvable(conflict - i), "round $round: $i is not needed in $conflict")
                }
            }
        }
        assertTrue(explained > 20, "Only $explained infeasible models")
    }

    // --- all solutions ---

    @Test
    fun `all solutions should be found once`() {
        cpOptimize {
            val x = intVar("x", 0..3)
            val y = intVar("y", 0..3)
            x + y eq 3
            maxOf(x, y) le 2
            val solutions = allSolutions()
            assertTrue(solutions.complete)
            assertEquals(setOf(1L to 2L, 2L to 1L), solutions.map { it["x"] to it["y"] }.toSet())
            assertEquals(2, solutions.size)

            x ge 3
            val none = allSolutions()
            assertTrue(none.complete)
            assertTrue(none.isEmpty())
        }
    }

    @Test
    fun `solution limit should be respected`() {
        cpOptimize {
            val x = intVar("x", 0..100)
            val solutions = allSolutions(limit = 5)
            assertEquals(5, solutions.size)
            assertFalse(solutions.complete)
            min(x)
            assertThrows<IllegalStateException> { allSolutions() }
        }
    }

    // --- monitoring ---

    @Test
    fun `log and statistics should be available`() {
        val lines = mutableListOf<String>()
        val solution = cpSolve {
            val items = List(12) { boolVar("i$it") }
            items.mapIndexed { i, item -> (7 * i + 3) * item }.sum() le 101
            max(items.mapIndexed { i, item -> (5 * i + 4) * item }.sum())
            onLog { lines += it }
        }
        assertTrue(lines.any { "CP-SAT" in it }, "log: $lines")
        assertEquals(solution.objectiveValue, solution.bestBound)
        assertTrue(solution.statistics!!.wallTime.isPositive())
    }

    @Test
    fun `exception in the log listener should be rethrown`() {
        assertThrows<UnsupportedOperationException> {
            cpSolve {
                intVar("x", 0..5) le 3
                onLog { throw UnsupportedOperationException() }
            }
        }
    }

    @Test
    fun `decision strategy should steer the first solution`() {
        for ((selection, expected) in listOf(DomainReductionStrategy.SELECT_MIN_VALUE to 0L, DomainReductionStrategy.SELECT_MAX_VALUE to 9L)) {
            val solution = cpSolve {
                numThreads = 1
                val x = intVar("x", 0..9)
                val y = intVar("y", 0..9)
                x ne y
                decisionStrategy(listOf(x), valueSelection = selection)
                parameters {
                    // Presolve can fix values before the strategy is used.
                    cpModelPresolve = false
                    searchBranching = SatParameters.SearchBranching.FIXED_SEARCH
                }
            }
            assertEquals(expected, solution["x"])
        }
    }

    @Test
    fun `relative gap should accept a nearly optimal solution`() {
        val solution = cpSolve {
            numThreads = 1
            val x = intVar("x", 100..200)
            x hint 200
            min(x)
            relativeGap = 10.0
            parameters { cpModelPresolve = false }
        }
        assertTrue(solution.optimal)
        assertTrue(solution.objectiveValue > solution.bestBound, "$solution, bound ${solution.bestBound}")
    }
}

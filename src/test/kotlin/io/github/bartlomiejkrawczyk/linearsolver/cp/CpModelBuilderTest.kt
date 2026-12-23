package io.github.bartlomiejkrawczyk.linearsolver.cp

import com.google.ortools.sat.CpSolverStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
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
}

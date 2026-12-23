package io.github.bartlomiejkrawczyk.linearsolver.cp

import com.google.ortools.sat.CpSolverStatus
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class CpSchedulingTest {

    private fun feasible(model: CpModelBuilder.() -> Unit): Boolean =
        when (val status = cpSolve { numThreads = 1; model() }.status) {
            CpSolverStatus.OPTIMAL -> true
            CpSolverStatus.INFEASIBLE -> false
            else -> error("Unexpected status $status")
        }

    @Test
    fun `noOverlap should separate intervals in time`() {
        for (a in 0..5) for (b in 0..5) {
            val expected = a + 2 <= b || b + 3 <= a
            assertEquals(expected, feasible { noOverlap(interval("a", a..a, 2), interval("b", b..b, 3)) }, "$a, $b")
        }
    }

    @Test
    fun `cumulative should limit the total demand at any time`() {
        for (a in 0..3) for (b in 0..3) for (capacity in 2..5) {
            val overlaps = a < b + 2 && b < a + 2
            val expected = capacity >= 3 && (!overlaps || capacity >= 5)
            val actual = feasible { cumulative(capacity, interval("a", a..a, 2) to 2, interval("b", b..b, 2) to 3) }
            assertEquals(expected, actual, "$a, $b, capacity $capacity")
        }
    }

    @Test
    fun `noOverlap2D should separate rectangles`() {
        for (x in 0..4) for (y in 0..4) {
            val expected = x + 1 <= 2 || 2 + 2 <= x || y + 2 <= 1 || 1 + 1 <= y
            val actual = feasible {
                noOverlap2D(rectangle("a", 2..2, 1..1, width = 2, height = 1), rectangle("b", x..x, y..y, width = 1, height = 2))
            }
            assertEquals(expected, actual, "$x, $y")
        }
    }

    @Test
    fun `variable duration should connect start and end`() {
        cpOptimize {
            val soak = interval("soak", start = 1..10, duration = 2..6)
            soak.start ge 3
            soak.end ge 8
            min(10 * soak.start + soak.duration)
            solve()
            assertEquals(listOf(3L, 5L, 8L), listOf(soak.startValue, soak.durationValue, soak.endValue))
            assertTrue(soak.isPresent)
        }
    }

    @Test
    fun `absent items should be ignored`() {
        cpOptimize {
            val fixed = interval("fixed", 0..0, 5)
            val extra = optionalInterval("extra", 0..2, 5)
            val stretch = optionalInterval("stretch", 0..2, 5..6)
            noOverlap(fixed, extra, stretch)
            cumulative(1, mapOf(fixed to 1, extra to 1))
            max(extra.present + stretch.present)
            assertTrue(solve().optimal)
            assertFalse(extra.isPresent)
            assertFalse(stretch.isPresent)
            assertThrows<IllegalStateException> { extra.startValue }
            assertThrows<IllegalStateException> { extra.endValue }
            assertEquals(5L, fixed.endValue)
        }
    }

    @Test
    fun `presence can be supplied and negated`() {
        cpOptimize {
            val first = boolVar("first")
            val a = optionalInterval("a", 0..0, 5, present = first)
            val b = optionalInterval("b", 0..0, 5, present = !first)
            noOverlap(a, b)
            max(2 * b.present + a.present)
            solve()
            assertFalse(a.isPresent)
            assertTrue(b.isPresent)
        }
    }

    @Test
    fun `negative sizes and demands should be rejected`() {
        cpOptimize {
            assertThrows<IllegalArgumentException> { interval("a", 0..5, -1) }
            assertThrows<IllegalArgumentException> { interval("b", 0..5, -1..2) }
            assertThrows<IllegalArgumentException> { rectangle("c", 0..5, 0..5, width = 1, height = -1) }
            assertThrows<IllegalArgumentException> { cumulative(1, interval("d", 0..5, 1) to -1) }
            assertThrows<IllegalArgumentException> { cumulative(-1, interval("e", 0..5, 1) to 1) }
        }
    }

    @Test
    fun `job shop FT06 should reach its known optimum`() {
        val jobs = listOf(
            listOf(2 to 1, 0 to 3, 1 to 6, 3 to 7, 5 to 3, 4 to 6),
            listOf(1 to 8, 2 to 5, 4 to 10, 5 to 10, 0 to 10, 3 to 4),
            listOf(2 to 5, 3 to 4, 5 to 8, 0 to 9, 1 to 1, 4 to 7),
            listOf(1 to 5, 0 to 5, 2 to 5, 3 to 3, 4 to 8, 5 to 9),
            listOf(2 to 9, 1 to 3, 4 to 5, 5 to 4, 0 to 3, 3 to 1),
            listOf(1 to 3, 3 to 3, 5 to 9, 0 to 10, 4 to 4, 2 to 1),
        )
        val solution = cpSolve {
            val tasks = jobs.mapIndexed { j, job ->
                job.mapIndexed { t, (machine, duration) -> machine to interval("job$j-$t", 0..200, duration) }
            }
            for (job in tasks) {
                job.zipWithNext { (_, before), (_, after) -> after.start ge before.end }
            }
            for ((_, onMachine) in tasks.flatten().groupBy({ it.first }, { it.second })) noOverlap(onMachine)
            min(maxOf(tasks.map { it.last().second.end }))
        }
        assertTrue(solution.optimal)
        assertEquals(55.0, solution.objectiveValue)
    }

    @Test
    fun `packing should choose the most valuable rectangles that fit`() {
        // A 4x4 container: the two 2x4 pieces (value 5 each) beat the 3x3 piece (value 8).
        cpOptimize {
            val sizes = listOf(Triple(3, 3, 8), Triple(2, 4, 5), Triple(2, 4, 5))
            val pieces = sizes.mapIndexed { i, (w, h, _) ->
                optionalRectangle("p$i", x = 0..4 - w, y = 0..4 - h, width = w, height = h)
            }
            noOverlap2D(pieces)
            max(pieces.zip(sizes).map { (piece, size) -> size.third * piece.present }.sum())
            assertEquals(10.0, solve().objectiveValue)
            assertEquals(listOf(false, true, true), pieces.map { it.isPresent })
            assertEquals(setOf(0L, 2L), pieces.drop(1).map { it.xValue }.toSet())
            assertThrows<IllegalStateException> { pieces[0].yValue }
        }
    }

    @Test
    fun `rectangle ends should limit it to a container`() {
        cpOptimize {
            val a = rectangle("a", x = 0..20, y = 0..10, width = 5, height = 3)
            a.xEnd le 20
            a.yEnd le 10
            max(a.x + a.y)
            solve()
            assertEquals(15L, a.xValue)
            assertEquals(7L, a.yValue)
        }
    }

    @Test
    fun `shift assignment should respect preferences and limits`() {
        val people = listOf("Ann", "Bob")
        val shifts = listOf("mon", "tue", "wed")
        val unwanted = setOf("Ann" to "mon", "Bob" to "tue")
        cpOptimize {
            val works = tensorBoolVar(listOf(people, shifts), namePrefix = "works")
            for (shift in shifts) exactlyOne(people.map { works[it, shift] })
            for (person in people) shifts.map { works[person, it] }.sum() le 2
            min(unwanted.map { (person, shift) -> works[person, shift] }.sum())
            assertEquals(0.0, solve().objectiveValue)
            assertTrue(works["Bob", "mon"].booleanValue)
            assertTrue(works["Ann", "tue"].booleanValue)
        }
    }

    @Test
    fun `custom tensors can hold intervals`() {
        cpOptimize {
            val tasks = vectorVar(listOf("a", "b"), namePrefix = "task") { name -> interval(name, 0..9, 2) }
            tasks["b"].start ge tasks["a"].end
            min(tasks["b"].end)
            assertEquals(4.0, solve().objectiveValue)
        }
    }
}

package io.github.bartlomiejkrawczyk.linearsolver.cp

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.time.Duration.Companion.seconds

/** Keeps the CP-SAT examples in README.md correct. */
class ReadmeExamplesTest {

    @Test
    fun scheduling() {
        cpOptimize {
            val cut = interval("cut", start = 0..100, duration = 4)
            val weld = interval("weld", start = 0..100, duration = 3)
            val paint = optionalInterval("paint", start = 0..100, duration = 5)
            val rush = boolVar("rush")

            noOverlap(cut, weld, paint)
            weld.start ge cut.end
            paint.start ge weld.end onlyIf paint.present
            paint.present eq 1 onlyIf !rush

            min(maxOf(cut.end, weld.end) + 10 * rush)
            timeLimit = 10.seconds
            solve()

            assertEquals(4L, weld.startValue)
            assertEquals(7L, weld.endValue)
            assertTrue(paint.isPresent)
        }
    }

    @Test
    fun placement() {
        val solution = cpSolve {
            val a = rectangle("a", x = 0..20, y = 0..10, width = 5, height = 3)
            val b = rectangle("b", x = 0..20, y = 0..10, width = 4, height = 6)
            noOverlap2D(a, b)

            a.yEnd le 6
            b.yEnd le 6
            min(maxOf(a.xEnd, b.xEnd))
        }
        assertEquals(9.0, solution.objectiveValue)
    }

    @Test
    fun `machines`() {
        cpOptimize {
            val durations = mapOf("robot" to 3, "manual" to 6)
            val jobs = listOf("red-1", "blue-1", "red-2").map { flexibleInterval(it, start = 0..40, durations = durations) }

            // Changing the color on the robot takes 2 units, but only between consecutive jobs.
            fun color(item: CpInterval) = item.name.substringBefore("-")
            sequence(jobs.map { it["robot"] }) { from, to -> if (color(from) == color(to)) 0 else 2 }
            noOverlap(jobs.map { it["manual"] })

            for (job in jobs) job.avoid(8..<10) // break

            min(maxOf(jobs.map { it.end }))
            solve()
            assertEquals(6L, jobs.maxOf { it.endValue })
            assertEquals(1, jobs.count { it.selected == "manual" })
        }
    }

    @Test
    fun `explanation`() {
        cpOptimize {
            val paint = interval("paint", start = 0..24, duration = 5)
            "opening hours" { paint.end le 16 }
            "delivery" { paint.start ge 13 }
            paint.start ne 3

            assertFalse(solve().hasSolution)
            assertEquals(
                listOf("opening hours: paint.start + 5 <= 16", "delivery: paint.start >= 13"),
                explainInfeasibility().map { it.toString() },
            )
        }
    }

    @Test
    fun `round trip`() {
        val distances = mapOf(setOf("A", "B") to 4, setOf("B", "C") to 3, setOf("A", "C") to 5)
        val solution = cpSolve {
            val arcs = arcsBetween(listOf("A", "B", "C"))
            circuit(arcs)
            min(arcs.map { distances.getValue(setOf(it.from, it.to)) * it.used }.sum())
        }
        assertEquals(12.0, solution.objectiveValue)
    }
}

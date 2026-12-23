package io.github.bartlomiejkrawczyk.linearsolver.cp

import org.junit.jupiter.api.Assertions.assertEquals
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
}

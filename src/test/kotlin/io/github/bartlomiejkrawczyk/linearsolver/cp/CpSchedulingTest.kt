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

    @Test
    fun `flexible interval should run on exactly one option`() {
        cpOptimize {
            val tasks = List(3) { flexibleInterval("t$it", 0..20, mapOf("fast" to 2, "slow" to 5)) }
            for (machine in listOf("fast", "slow")) noOverlap(tasks.map { it[machine] })
            min(maxOf(tasks.map { it.end }))
            assertEquals(5.0, solve().objectiveValue)
            assertEquals(listOf("fast", "fast", "slow"), tasks.map { it.selected }.sorted())
            for (task in tasks) {
                assertEquals(if (task.selected == "fast") 2L else 5L, task.durationValue)
                assertEquals(1, task.options.values.count { it.isPresent })
                assertEquals(task.endValue, task[task.selected].endValue)
            }
            assertThrows<IllegalArgumentException> { tasks[0]["unknown"] }
        }
    }

    @Test
    fun `flexible interval can be left out`() {
        cpOptimize {
            val present = boolVar("present")
            val task = flexibleInterval("t", 0..5, mapOf(1 to 2, 2 to 3), present)
            noOverlap(task, interval("blocker", 0..0, 20))
            max(present)
            solve()
            assertFalse(task.isPresent)
            assertTrue(task.options.values.none { it.isPresent })
            assertThrows<IllegalStateException> { task.selected }
        }
    }

    @Test
    fun `task should avoid breaks`() {
        for (start in 0..9) {
            val occupied = start until start + 2
            val expected = occupied.none { it in 3..4 || it == 7 }
            // Overlapping, adjacent and empty ranges are allowed.
            val actual = feasible { interval("t", start..start, 2).avoid(3..<5, 4..4, 7..7, 9..<9) }
            assertEquals(expected, actual, "start $start")
        }
    }

    @Test
    fun `sequence should leave setup time only between consecutive tasks`() {
        // a -> b -> c needs 1 + 1, although going from a to c directly would need 50.
        val setup = mapOf(("a" to "b") to 1, ("b" to "c") to 1)
        cpOptimize {
            val tasks = listOf("a", "b", "c").map { interval(it, 0..200, 2) }
            val line = sequence(tasks) { from, to -> setup[from.name to to.name] ?: 50 }
            min(maxOf(tasks.map { it.end }))
            assertEquals(8.0, solve().objectiveValue)
            assertEquals(listOf("a", "b", "c"), line.order.map { it.name })
            assertTrue(line.follows(tasks[0], tasks[1]).booleanValue)
            assertFalse(line.follows(tasks[0], tasks[2]).booleanValue)
            assertThrows<IllegalArgumentException> { line.follows(tasks[0], tasks[0]) }
        }
    }

    @Test
    fun `sequence should match brute force`() {
        val setup = listOf(listOf(0, 1, 4), listOf(3, 0, 0), listOf(2, 2, 0))
        for (a in 0..6) for (b in 0..6) for (c in 0..6) {
            val starts = listOf(a, b, c)
            val expected = starts.indices.sortedBy { starts[it] }.zipWithNext().all { (i, j) ->
                starts[j] >= starts[i] + 1 + setup[i][j]
            }
            val actual = feasible {
                val tasks = starts.mapIndexed { i, start -> interval("$i", start..start, 1) }
                sequence(tasks) { from, to -> setup[from.name.toInt()][to.name.toInt()] }
            }
            assertEquals(expected, actual, "$starts")
        }
    }

    @Test
    fun `sequence should skip absent tasks`() {
        for (presentCount in 0..3) {
            cpOptimize {
                val tasks = List(3) { optionalInterval("t$it", 0..50, 2) }
                val line = sequence(tasks) { _, _ -> 3 }
                tasks.map { it.present }.sum() eq presentCount
                solve()
                assertEquals(presentCount, line.order.size)
                assertEquals(tasks.filter { it.isPresent }.toSet(), line.order.toSet())
                line.order.zipWithNext { a, b -> assertTrue(b.startValue >= a.endValue + 3) }
            }
        }
    }

    @Test
    fun `sequence of optional tasks without duration should have one complete order`() {
        cpOptimize {
            val tasks = List(3) { optionalInterval("t$it", 0..0, 0) }
            val line = sequence(tasks)
            allOf(tasks.map { it.present })
            val orders = allSolutions().map { solution ->
                tasks.flatMap { a -> tasks.filter { it != a }.map { b -> a to b } }
                    .filter { (a, b) -> solution.value(line.follows(a, b)) == 1.0 }
                    .toSet()
            }
            // Three tasks have six orders with two steps each. A closed loop would have three.
            assertEquals(6, orders.size)
            assertTrue(orders.all { it.size == 2 })
        }
    }

    @Test
    fun `sequences without tasks or with one task should be allowed`() {
        cpOptimize {
            val none = sequence(emptyList())
            val one = sequence(listOf(interval("only", 0..5, 1)))
            assertTrue(solve().optimal)
            assertTrue(none.order.isEmpty())
            assertEquals(1, one.order.size)
        }
    }

    @Test
    fun `reservoir should keep its level at every moment`() {
        for (a in 0..2) for (b in 0..2) for (active in listOf(true, false)) {
            val changes = listOf(a to -3) + if (active) listOf(b to 2) else emptyList()
            val expected = (0..2).all { time -> 1 + 1 + changes.filter { it.first <= time }.sumOf { it.second } in 0..4 }
            val actual = feasible {
                val filled = boolVar("filled")
                filled eq (if (active) 1 else 0)
                val events = listOf(CpEvent(intVar("a", a..a), -3), CpEvent(intVar("b", b..b) + 0, 2, filled))
                reservoir(levels = 0..4, initial = 2, events = events)
            }
            assertEquals(expected, actual, "$a, $b, active = $active")
        }
        cpOptimize { assertThrows<IllegalArgumentException> { reservoir(1..4, initial = 0, events = emptyList()) } }
    }

    @Test
    fun `capacity and demand can be chosen by the solver`() {
        cpOptimize {
            val workers = intVar("workers", 0..10)
            val extra = intVar("extra", 0..3)
            val tasks = List(2) { interval("t$it", 0..0, 2) }
            cumulative(workers + 1, mapOf(tasks[0] to extra + workers - workers + 1, tasks[1] to constant(4)))
            extra ge 2
            min(workers)
            assertEquals(6.0, solve().objectiveValue)
        }
    }

    @Test
    fun `rotatable rectangle should turn to fit`() {
        cpOptimize {
            val a = rectangle("a", 0..9, 0..9, width = 5, height = 2, rotatable = true)
            val b = optionalRectangle("b", 0..9, 0..9, width = 2, height = 5, rotatable = true)
            val square = rectangle("square", 0..9, 0..9, width = 3, height = 3, rotatable = true)
            b.present eq 1
            noOverlap2D(a, b)
            for (r in listOf(a, b)) {
                r.xEnd le 4
                r.yEnd le 5
            }
            assertTrue(solve().optimal)
            assertTrue(a.isRotated)
            assertFalse(b.isRotated)
            assertEquals(listOf(2L, 5L), listOf(a.widthValue, a.heightValue))
            assertEquals(setOf(0L, 2L), setOf(a.xValue, b.xValue))
            assertFalse(square.isRotated)
            assertEquals(3L, square.widthValue)
        }
    }

    @Test
    fun `circuit should find the shortest round trip`() {
        val cities = mapOf("A" to (0 to 0), "B" to (4 to 0), "C" to (4 to 3), "D" to (0 to 3), "E" to (2 to 5))
        fun distance(a: String, b: String): Int {
            val (x1, y1) = cities.getValue(a)
            val (x2, y2) = cities.getValue(b)
            return (x1 - x2) * (x1 - x2) + (y1 - y2) * (y1 - y2)
        }
        fun permutations(items: List<String>): List<List<String>> =
            if (items.isEmpty()) listOf(emptyList()) else items.flatMap { i -> permutations(items - i).map { listOf(i) + it } }

        val best = permutations(listOf("B", "C", "D", "E")).minOf { trip ->
            (listOf("A") + trip + "A").zipWithNext().sumOf { (a, b) -> distance(a, b) }
        }
        val solution = cpSolve {
            val arcs = arcsBetween(cities.keys)
            circuit(arcs)
            min(arcs.map { distance(it.from, it.to) * it.used }.sum())
        }
        assertEquals(best.toDouble(), solution.objectiveValue)
    }

    @Test
    fun `circuit should allow skipping nodes with an arc to themselves`() {
        cpOptimize {
            val skipped = listOf("a", "b", "c", "d").associateWith { boolVar("skip_$it") }
            circuit(arcsBetween(skipped.keys) + skipped.map { (node, skip) -> CpArc(node, node, skip) })
            skipped.values.sum() eq 2
            assertTrue(solve().optimal)
            // A single remaining node cannot form a trip.
            skipped.values.sum() eq 3
            assertFalse(solve().hasSolution)
        }
    }

    @Test
    fun `multiple circuits should return to the depot`() {
        cpOptimize {
            // Each customer is close to the depot, but far from the others.
            val customers = listOf("a", "b", "c")
            val arcs = arcsBetween(customers + "depot")
            multipleCircuit("depot", arcs)
            min(arcs.map { (if ("depot" in listOf(it.from, it.to)) 1 else 10) * it.used }.sum())
            assertEquals(6.0, solve().objectiveValue)

            // With one vehicle, all customers share a trip.
            arcs.filter { it.from == "depot" }.map { it.used }.sum() le 1
            assertEquals(22.0, solve().objectiveValue)
            assertThrows<IllegalArgumentException> { multipleCircuit("elsewhere", arcs) }
        }
    }
}

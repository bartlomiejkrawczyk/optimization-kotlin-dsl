package io.github.bartlomiejkrawczyk.linearsolver.model

import com.google.ortools.linearsolver.MPSolver.ResultStatus
import io.github.bartlomiejkrawczyk.linearsolver.constraint.Relationship
import io.github.bartlomiejkrawczyk.linearsolver.expression.Variable
import io.github.bartlomiejkrawczyk.linearsolver.expression.VariableName
import io.github.bartlomiejkrawczyk.linearsolver.expression.NumericVariable
import io.github.bartlomiejkrawczyk.linearsolver.objective.Goal
import io.github.bartlomiejkrawczyk.linearsolver.optimize
import io.github.bartlomiejkrawczyk.linearsolver.solve
import io.github.bartlomiejkrawczyk.linearsolver.solver.SolverType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.measureTimedValue

class SolverConfigurationBuilderTest {

    private val delta = 1e-6

    // --- validation ---

    private val solvers = listOf(SolverType.SCIP, SolverType.GLOP, SolverType.CBC, SolverType.SAT, SolverType.CLP)

    @Test
    fun `constraints should be optional`() {
        for (type in solvers) {
            optimize {
                solver(type)
                val x = numVar("x", lowerBound = 0, upperBound = 3)
                max(x)
                val solution = solve()
                assertEquals(ResultStatus.OPTIMAL, solution.status, "$type")
                assertEquals(3.0, x.solutionValue, delta, "$type")
                assertTrue(constraints.isEmpty() && solution.config.constraints.isEmpty())
            }
        }
        val quadratic = solve {
            val x = numVar("x", lowerBound = 0, upperBound = 3)
            max(x * x)
        }
        assertEquals(9.0, quadratic.objectiveValue, 1e-3)
    }

    @Test
    fun `objective should be optional`() {
        for (type in solvers) {
            for (constrained in listOf(true, false)) {
                val solution = solve {
                    solver(type)
                    val x = numVar("x", lowerBound = 0, upperBound = 3)
                    if (constrained) x ge 2
                }
                assertEquals(ResultStatus.OPTIMAL, solution.status, "$type")
                assertTrue(solution["x"] in (if (constrained) 2.0 - delta else -delta)..(3 + delta))
                assertThrows<IllegalStateException> { solution.objectiveValue }
                assertThrows<IllegalStateException> { solution.bestBound }
                assertFalse("Objective" in solution.toString())
            }
        }
    }

    @Test
    fun `build should require a variable`() {
        assertThrows<IllegalStateException> { solve { } }
    }

    @Test
    fun `equal constraints should have their own handles`() {
        optimize {
            solver(SolverType.GLOP)
            val x = numVar("x")
            val first = x le 1
            val second = x le 1
            max(x)
            solve()
            assertEquals(first.copy(constraint = null), second.copy(constraint = null))
            assertTrue(first.constraint!!.index() != second.constraint!!.index())
        }
    }

    @Test
    fun `variable names should be unique across types`() {
        optimize {
            intVar("x")
            assertThrows<IllegalArgumentException> { intVar("x") }
            assertThrows<IllegalArgumentException> { numVar("x") }
            assertThrows<IllegalArgumentException> { boolVar("x") }
        }
    }

    @Test
    fun `unnamed variables should get distinct names`() {
        val names = optimize { listOf(intVar(), numVar(), boolVar()).map { it.name.value } }
        assertEquals(3, names.toSet().size)
    }

    @Test
    fun `undeclared variables should be rejected in constraints`() {
        val error = assertThrows<IllegalStateException> {
            solve {
                val x = numVar("x")
                x + (3 x "typo") le 1
                max(x)
            }
        }
        assertTrue(error.message!!.contains("typo"))
    }

    @Test
    fun `undeclared variables should be rejected in the objective`() {
        val error = assertThrows<IllegalStateException> {
            solve {
                numVar("x") le 1
                max(3 x "typo")
            }
        }
        assertTrue(error.message!!.contains("typo"))
    }

    // --- variables ---

    @Test
    fun `bounds should limit variables`() {
        optimize {
            val low = numVar("low", lowerBound = -2.5)
            val high = numVar("high", upperBound = 7)
            low + high le 100
            min(low - high)
            solve()
            assertEquals(-2.5, low.solutionValue, delta)
            assertEquals(7.0, high.solutionValue, delta)
        }
    }

    @Test
    fun `variable types should restrict their values`() {
        optimize {
            val integer = intVar("integer")
            val number = numVar("number")
            val bool = boolVar("bool")
            integer le 2.5
            number le 2.5
            bool le 2.5
            max(integer + number + bool)
            solve()
            assertEquals(2, integer.integerValue)
            assertEquals(2.5, number.solutionValue, delta)
            assertEquals(1.0, bool.solutionValue, delta)
            assertTrue(bool.booleanValue)
        }
    }

    @Test
    fun `vector and tensor variables should be named by key and registered`() {
        optimize {
            val vector = vectorIntVar(listOf("a", "b"), namePrefix = "v", lowerBound = 1, upperBound = 4)
            val tensor = tensorNumVar(listOf(listOf("a", "b"), listOf("c")), namePrefix = "t", upperBound = 3)
            val flags = tensorBoolVar(listOf(listOf(1, 2), listOf(3)))
            assertEquals("v_b", vector["b"].name.value)
            assertEquals("t_a_c", tensor["a", "c"].name.value)
            assertEquals("x_2_3", flags[2, 3].name.value)
            assertEquals(6, variables.size)

            vector["a"] + tensor["b", "c"] + flags[1, 3] le 100
            max(vector["a"] + tensor["b", "c"] + flags[1, 3])
            solve()
            assertEquals(4.0, vector["a"].solutionValue, delta)
            assertEquals(3.0, tensor["b", "c"].solutionValue, delta)
            assertEquals(1.0, flags[1, 3].solutionValue, delta)
        }
    }

    @Test
    fun `cartesianProduct should combine all keys in order`() {
        assertEquals(
            listOf(listOf(1, 3), listOf(1, 4), listOf(2, 3), listOf(2, 4)),
            cartesianProduct(listOf(listOf(1, 2), listOf(3, 4))).toList(),
        )
    }

    // --- constraints ---

    @Test
    fun `relations should bind with expressions and numbers on either side`() {
        optimize {
            val a = numVar("a")
            val b = numVar("b")
            val c = numVar("c")
            val d = numVar("d")
            val e = numVar("e")
            a ge 2
            3 le b
            c eq a + b
            4 eq d
            e ge c + 1
            min(a + b + c + d + e)
            solve()
            assertEquals(
                listOf(2.0, 3.0, 5.0, 4.0, 6.0),
                listOf(a, b, c, d, e).map { it.solutionValue },
            )
        }
    }

    @Test
    fun `constants on both sides of a constraint should be moved to its bound`() {
        optimize {
            val x = numVar("x")
            2 * x + 3 le x + 10
            max(x)
            solve()
            assertEquals(7.0, x.solutionValue, delta)
        }
    }

    @Test
    fun `constraint block should reject constraints it would drop`() {
        optimize {
            val x = numVar("x")
            val y = boolVar("y")
            val unnamed = assertThrows<IllegalArgumentException> {
                constraint {
                    x le 1
                    x le 5
                }
            }
            assertTrue(unnamed.message!!.contains("x <= 1"), unnamed.message)

            val named = assertThrows<IllegalArgumentException> {
                "limits" {
                    y or y
                    3 ge x
                    x eq 5
                }
            }
            assertTrue(named.message!!.contains("limits: 3 >= x"), named.message)
            assertTrue(named.message!!.contains("1 <= "), named.message)
            assertTrue(constraints.isEmpty())
        }
    }

    @Test
    fun `constraint block should reject a dropped constraint before an existing one`() {
        optimize {
            val x = numVar("x")
            val existing = x le 5
            assertThrows<IllegalArgumentException> {
                constraint {
                    x le 1
                    existing
                }
            }
        }
    }

    @Test
    fun `constraint block should allow several statements for one constraint`() {
        optimize {
            val x = numVar("x")
            val tight = true
            constraint {
                val doubled = x + x
                if (tight) doubled le 4 else doubled le 8
            }
            max(x)
            solve()
            assertEquals(2.0, x.solutionValue, delta)
        }
    }

    @Test
    fun `empty sums should count as zero in constraints`() {
        optimize {
            val x = numVar("x")
            x le emptyList<Variable>().sum() + 3
            emptyList<Variable>().sum() le 1
            max(x)
            assertEquals(ResultStatus.OPTIMAL, solve().status)
            assertEquals(3.0, x.solutionValue, delta)

            emptyList<Variable>().sum() ge 1
            assertEquals(ResultStatus.INFEASIBLE, solve().status)
        }
    }

    // --- search limits ---

    /** Finding a solution is easy, but proving that it is optimal takes far too long. */
    private fun SolverConfigurationBuilder.hardModel() {
        val random = Random(7)
        val items = List(200) { boolVar("item$it") }
        repeat(30) {
            items.map { item -> random.nextInt(1, 1000) * item }.sum() le 30000
        }
        max(items.map { item -> random.nextInt(500, 1000) * item }.sum())
    }

    @Test
    fun `time limit should end the search with the best solution so far`() {
        optimize {
            hardModel()
            timeLimit = 500.milliseconds
            val (solution, elapsed) = measureTimedValue { solve() }
            assertEquals(ResultStatus.FEASIBLE, solution.status)
            assertTrue(solution.objectiveValue > 0)
            assertTrue(elapsed < 10.seconds, "took $elapsed")
        }
    }

    @Test
    fun `tiny and infinite time limits should be respected`() {
        optimize {
            hardModel()
            timeLimit = 1.nanoseconds
            assertTrue(solve().status != ResultStatus.OPTIMAL)
        }
        optimize {
            val x = intVar("x")
            x le 3.5
            max(x)
            timeLimit = Duration.INFINITE
            assertEquals(ResultStatus.OPTIMAL, solve().status)
        }
    }

    @Test
    fun `search should start from the hinted solution`() {
        for (type in listOf(SolverType.SCIP, SolverType.SAT)) {
            optimize {
                solver(type)
                hardModel()
                timeLimit = 1.seconds
                val good = solve()
                for (variable in variables.values) variable hint good[variable.name.value]
                timeLimit = 300.milliseconds
                val hinted = solve()
                assertTrue(hinted.objectiveValue >= good.objectiveValue - delta, "$type")
            }
        }
    }

    @Test
    fun `hints should not change the result`() {
        for (type in solvers) {
            optimize {
                solver(type)
                val x = numVar("x", lowerBound = 0, upperBound = 9)
                val y = numVar("y", lowerBound = 0, upperBound = 9)
                val open = boolVar("open")
                x + y + open le 5
                max(2 * x + y + open)
                // Neither complete nor allowed by the constraint.
                x hint 1
                x hint 8.5
                open hint true
                assertEquals(10.0, solve().objectiveValue, delta, "$type")
            }
        }
        optimize {
            val x = numVar("x", lowerBound = 0, upperBound = 9)
            numVar("other", upperBound = 1)
            max(x * x)
            x hint 3
            assertEquals(81.0, solve().objectiveValue, 1e-3)
        }
    }

    @Test
    fun `invalid hints should be rejected`() {
        optimize {
            val x = numVar("x", upperBound = 1)
            assertThrows<IllegalArgumentException> { x hint Double.NaN }
            NumericVariable(VariableName("unknown")) hint 1
            assertTrue("unknown" in assertThrows<IllegalStateException> { solve() }.message!!)
            clear()
            max(numVar("x", upperBound = 1))
            assertEquals(1.0, solve().objectiveValue, delta)
        }
    }

    @Test
    fun `relative gap should accept a solution close to the bound`() {
        optimize {
            hardModel()
            timeLimit = 30.seconds
            relativeGap = 0.5
            val solution = solve()
            assertEquals(ResultStatus.OPTIMAL, solution.status)
            assertTrue(solution.config.objective.bestBound() > solution.objectiveValue + 1)
        }
    }

    @Test
    fun `search limits should work with a linear solver`() {
        optimize {
            solver(SolverType.GLOP_LINEAR_PROGRAMMING)
            val x = numVar("x")
            x le 3
            max(x)
            timeLimit = 10.seconds
            relativeGap = 0.1
            assertEquals(ResultStatus.OPTIMAL, solve().status)
            assertEquals(3.0, x.solutionValue, delta)
        }
    }

    @Test
    fun `invalid search limits should be rejected`() {
        optimize {
            assertThrows<IllegalArgumentException> { timeLimit = Duration.ZERO }
            assertThrows<IllegalArgumentException> { relativeGap = -0.1 }
            assertThrows<IllegalArgumentException> { relativeGap = Double.NaN }
            assertNull(timeLimit)
            assertNull(relativeGap)
        }
    }

    @Test
    fun `named and explicit constraints should reach the solver`() {
        val solution = solve {
            val x = numVar("x")
            "limit" { x le 3 }
            constraint(x, x + 1, Relationship.LESS_EQUALS)
            max(x)
        }
        assertEquals(2, solution.constraints.size)
        assertEquals("limit", solution.constraints.first().name())
        assertEquals(3.0, solution["x"], delta)
    }

    // --- objective ---

    @Test
    fun `all objective forms should be equivalent`() {
        val forms = listOf<SolverConfigurationBuilder.(Variable) -> Unit>(
            { max(it) },
            { max { it } },
            { it to Goal.MAX },
            { objective { max(it) } },
            { objective { it to Goal.MAX } },
        )
        for (form in forms) {
            val solution = solve {
                val x = numVar("x", lowerBound = 0)
                x le 8
                form(x)
            }
            assertEquals(8.0, solution.objectiveValue, delta)
        }
    }

    @Test
    fun `last objective should win`() {
        val solution = solve {
            val x = numVar("x", lowerBound = 1)
            x le 8
            max(x)
            min { x }
        }
        assertEquals(1.0, solution.objectiveValue, delta)
    }

    @Test
    fun `objective value should include the constant term`() {
        val solution = solve {
            val x = numVar("x")
            x ge 2
            min(3 * x + 5)
        }
        assertEquals(11.0, solution.objectiveValue, delta)
    }

    @Test
    fun `maxmin should maximize the smallest expression`() {
        val solution = solve {
            val x = numVar("x")
            val y = numVar("y")
            x + y le 10
            maxmin(x, y - 2)
        }
        assertEquals(4.0, solution.objectiveValue, delta)
    }

    @Test
    fun `minmax should minimize the largest expression`() {
        val solution = solve {
            val x = numVar("x")
            val y = numVar("y")
            x + y ge 10
            minmax(x, y + 2)
        }
        assertEquals(6.0, solution.objectiveValue, delta)
    }

    @Test
    fun `maxVar and minVar should be tight when optimized`() {
        optimize {
            val x = numVar("x")
            val y = numVar("y")
            x eq 3
            y eq 8
            val (largest, _) = maxVar(x, y)
            val (smallest, _) = minVar(x, y)
            min(largest - smallest)
            solve()
            assertEquals(8.0, largest.solutionValue, delta)
            assertEquals(3.0, smallest.solutionValue, delta)
        }
    }

    @Test
    fun `absoluteVar should measure distance in both directions`() {
        for (target in listOf(-4, 4)) {
            val solution = solve {
                val x = numVar("x")
                x eq target
                val (_, _, absolute) = absoluteVar(x)
                min(absolute)
            }
            assertEquals(4.0, solution.objectiveValue, delta)
        }
    }

    // --- lifecycle ---

    @Test
    fun `optimize should allow solving again after adding constraints`() {
        optimize {
            val x = numVar("x")
            x le 10
            max(x)
            assertEquals(10.0, solve().objectiveValue, delta)
            x le 6
            assertEquals(6.0, solve().objectiveValue, delta)
            assertEquals(ResultStatus.OPTIMAL, status)
        }
    }

    @Test
    fun `clear should reset the model`() {
        optimize {
            numVar("x") le 1
            min(numVar())
            clear()
            assertTrue(variables.isEmpty())
            assertTrue(constraints.isEmpty())
            assertNull(objective)
            assertEquals("x1", numVar().name.value)
        }
    }

    @Test
    fun `builder should print the model`() {
        val text = optimize {
            solver(SolverType.GLOP)
            numThreads = 2
            timeLimit = 3.seconds
            relativeGap = 0.05
            val x = numVar("x", lowerBound = 0, upperBound = 4)
            val y = intVar("y", lowerBound = 1)
            val z = numVar("z", upperBound = 9)
            "cap" { x + y le 3 }
            max(x + z)
            toString()
        }
        for (part in listOf("GLOP", "Num Threads: 2", "Time Limit: 3s", "Relative Gap: 0.05", "max: x + z", "0 <= x <= 4", "1 <= (int) y", "z <= 9", "cap: x + y <= 3")) {
            assertTrue(part in text, "Missing '$part' in:\n$text")
        }
    }
}

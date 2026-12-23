package io.github.bartlomiejkrawczyk.linearsolver.objective

import com.google.ortools.linearsolver.MPSolver.BasisStatus
import com.google.ortools.linearsolver.MPSolver.ResultStatus
import io.github.bartlomiejkrawczyk.linearsolver.constraint.Constraint
import io.github.bartlomiejkrawczyk.linearsolver.constraint.Relationship
import io.github.bartlomiejkrawczyk.linearsolver.expression.LinearExpression
import io.github.bartlomiejkrawczyk.linearsolver.optimize
import io.github.bartlomiejkrawczyk.linearsolver.solve
import io.github.bartlomiejkrawczyk.linearsolver.solver.SolverType
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows

class SolutionTest {

    private val delta = 1e-6

    @Test
    fun `solution should expose variables by name`() {
        val solution = solve {
            val x = intVar("x")
            x le 3
            max(x)
        }
        assertTrue(solution.optimal)
        assertEquals(3, solution["x"].integerValue)
        assertThrows<IllegalArgumentException> { solution["missing"] }
    }

    @Test
    fun `contradicting constraints should be infeasible`() {
        val solution = solve {
            val x = intVar("x")
            x le 1
            x ge 2
            max(x)
        }
        assertEquals(ResultStatus.INFEASIBLE, solution.status)
        assertFalse(solution.optimal)
        assertTrue("Status: INFEASIBLE" in solution.toString())
    }

    @Test
    fun `linear solver should expose dual values`() {
        optimize {
            solver(SolverType.GLOP_LINEAR_PROGRAMMING)
            val x = numVar("x", lowerBound = 0)
            val binding = x le 4
            val slack = x le 9
            val goal = max(3 * x)
            val solution = solve()

            assertEquals(3.0, binding.dualValue, delta)
            assertEquals(0.0, slack.dualValue, delta)
            assertEquals(BasisStatus.BASIC, slack.basisStatus)
            assertEquals(12.0, goal.value, delta)
            assertTrue("dualValue = 3" in solution.toString())
        }
    }

    @Test
    fun `integer solution should expose its bound and omit dual values`() {
        optimize {
            val x = intVar("x")
            x le 4.5
            val goal = max(x)
            val solution = solve()

            assertEquals(4.0, goal.bestBound, delta)
            val text = solution.toString()
            assertTrue("Status: OPTIMAL" in text)
            assertTrue("x = 4" in text)
            assertFalse("dualValue" in text)
        }
    }

    @Test
    fun `continuous model on an integer solver should omit dual values`() {
        val solution = solve {
            solver(SolverType.SCIP)
            val x = numVar("x")
            x le 4
            max(x)
        }
        assertFalse("dualValue" in solution.toString())
    }

    @Test
    fun `model should be exported in LP format`() {
        val text = solve {
            val x = intVar("x")
            "limit" { 2 * x le 9 }
            max(x)
        }.exportModelAsLpFormat()
        assertTrue("Maximize" in text)
        assertTrue("limit" in text)
    }

    @Test
    fun `solver results are not available before solving`() {
        val expression = LinearExpression(constant = 1.0)
        val constraint = Constraint(left = expression, right = expression, relationship = Relationship.EQUALS)
        val objective = Objective(expression, Goal.MIN)
        assertThrows<IllegalStateException> { constraint.dualValue }
        assertThrows<IllegalStateException> { constraint.basisStatus }
        assertThrows<IllegalStateException> { objective.value }
        assertThrows<IllegalStateException> { objective.bestBound }
    }

    @Test
    fun `results without a solution should not be readable`() {
        for (type in listOf(SolverType.SCIP, SolverType.GLOP, SolverType.CBC, SolverType.SAT, SolverType.CLP)) {
            optimize {
                solver(type)
                val x = numVar("x", lowerBound = 0, upperBound = 10)
                val low = x le 5
                val goal = max(x)
                assertTrue(solve().hasSolution)
                assertEquals(5.0, x.solutionValue, delta)

                // The earlier result must not remain readable.
                x ge 6
                val solution = solve()
                assertEquals(ResultStatus.INFEASIBLE, solution.status, "$type")
                assertFalse(solution.hasSolution)
                assertThrows<IllegalStateException> { solution.objectiveValue }
                assertThrows<IllegalStateException> { goal.value }
                assertThrows<IllegalStateException> { goal.bestBound }
                assertThrows<IllegalStateException> { x.solutionValue }
                assertThrows<IllegalStateException> { x.integerValue }
                assertThrows<IllegalStateException> { x.booleanValue }
                assertThrows<IllegalStateException> { solution["x"].solutionValue }
                assertThrows<IllegalStateException> { low.dualValue }
                assertThrows<IllegalStateException> { low.basisStatus }
                assertFalse("value =" in solution.toString())
                assertTrue("Status: INFEASIBLE" in solution.toString())
            }
        }
    }

    @Test
    fun `unbounded models should have no values`() {
        fun unbounded(type: SolverType) = solve {
            solver(type)
            val x = numVar("x", lowerBound = 0)
            x ge 2
            max(x)
        }
        for (type in listOf(SolverType.SCIP, SolverType.GLOP, SolverType.CBC, SolverType.CLP)) {
            assertFalse(unbounded(type).hasSolution, "$type")
        }
        val error = assertThrows<IllegalStateException> { unbounded(SolverType.SAT) }
        assertTrue("SAT" in error.message!! && "unbounded" in error.message!!)
    }

    @Test
    fun `dual values should not be readable on an integer solver`() {
        optimize {
            val x = numVar("x")
            val limit = x le 4
            max(x)
            solve()
            assertThrows<IllegalStateException> { limit.dualValue }
            assertThrows<IllegalStateException> { limit.basisStatus }
        }
    }
}

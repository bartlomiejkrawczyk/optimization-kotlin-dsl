# Quadratic Models and Missing Solutions Implementation Plan

**Goal:** Quadratic objectives and constraints in `solve { }`, and results that throw when there is no solution.

**Architecture:** `Expression` and the new `QuadraticExpression` share a `Polynomial` interface that constraints and objectives accept. The builder translates the linear part to `MPSolver` as before; for quadratic models it exports that to a proto, adds the quadratic parts, solves with SCIP and loads the result back.

**Tech Stack:** Kotlin 2.3 language level, OR-Tools 9.15, JUnit 6.

**Spec:** `docs/superpowers/specs/2026-12-23-quadratic-and-no-solution-design.md`. Executed inline, in order, test first.

## Global Constraints

- No new dependency; `explicitApi()`; Java 17 bytecode; `apiDump` after API changes.
- A quadratic term is never dropped silently. Linear models are solved exactly as before.

## Review Focus

- `build()` on a quadratic model would return a solver without the quadratic part: it must throw and point to `solve()` (Task 3).
- Solving again after the model became infeasible: old values must not be readable (Task 1).
- Undeclared variables that only occur in a quadratic term: rejected by name (Task 3).
- Terms that cancel out: the model stays linear and works on any solver (Task 3).
- `relativeGap` and `numThreads` set together: both reach SCIP (Task 3).

### Task 1: Missing solutions

Files: `objective/Solution.kt`, `objective/Objective.kt`, `constraint/Constraint.kt`, `expression/Variable.kt`, `model/SolverConfigurationBuilder.kt`; tests in `SolutionTest.kt`.

Produces: `Solution.hasSolution: Boolean`. A solve without a solution clears the native handles on variables, constraints and objective, so their accessors throw `IllegalStateException`.

- [x] Tests: infeasible on SCIP, GLOP, CBC, SAT, CLP; `toString()` without values; solving again after becoming infeasible; dual values on SCIP throw; SAT unbounded gives a readable error
- [x] Implement, run tests

### Task 2: Quadratic expressions

Files: create `expression/Polynomial.kt`, `expression/QuadraticExpression.kt`; modify `Expression.kt`, `OptimizerExtensions.kt`; tests in `QuadraticExpressionTest.kt`.

Produces: `Polynomial { coefficients; constant; quadraticCoefficients: Map<VariablePair, Double> }`, `VariablePair(a, b)` (unordered), `Expression.times(Expression): QuadraticExpression`, `sum` over `Polynomial`.

- [x] Tests: expansion, symmetry, cancellation, all operators with numbers and expressions on both sides, `sum`, `toString()`
- [x] Implement, run tests

### Task 3: Quadratic models

Files: `ConstraintBuilder.kt`, `ObjectiveBuilder.kt`, `Constraint.kt`, `Objective.kt`, `SolverConfigurationBuilder.kt`; create `model/QuadraticModel.kt` (proto translation and solving); tests in `QuadraticProgrammingTest.kt`.

- [x] Tests: known optima (convex, non-convex, integer, quadratic constraint, mixed); every relation; named blocks; infeasible; unbounded; limits; other solver rejected; Review Focus items
- [x] Implement, run tests

### Task 4: Documentation

- [x] README section (example also run as a test), `CLAUDE.md`, `apiDump`, full build

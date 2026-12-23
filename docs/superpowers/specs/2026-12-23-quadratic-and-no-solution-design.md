# Quadratic models and missing solutions: design

Two changes to the linear DSL before 2.0:

1. Quadratic objectives and constraints inside `solve { }` and `optimize { }`.
2. Reading a result that does not exist throws, instead of returning `0.0`.

The other requested cleanup and CP-SAT additions are already on `master` and are not part of this work.

## Goals and limits

- `min(x * x - 3 * x)` and `x * y le 16` work with continuous, integer and boolean variables.
- A quadratic term is never dropped silently. Where it is unsupported, the code does not compile or throws.
- Purely linear models are translated and solved exactly as before.
- No new dependency.
- Not included: powers above 2, `sin`, `exp` and similar (no route found in OR-Tools for Java), and quadratics in the CP-SAT DSL, which has `product`.

## Approaches

| Approach | Trade-off |
|---|---|
| **Inside `solve { }` (chosen by the user)** | One DSL to learn; dual values and LP export are unavailable for quadratic models |
| Separate `quadraticSolve { }` | Leaves linear code untouched, but duplicates variables, constraints and tensors |

## Verified solver behaviour (OR-Tools 9.15, called from Java)

- `MPSolver.solveWithProto` with SCIP solves convex, non-convex and integer quadratic objectives, and quadratic constraints.
- HiGHS ignores the quadratic objective and still reports `OPTIMAL`. PDLP ignores integrality. Both reject quadratic constraints.
- `loadSolutionFromProto` copies variable values, objective value and bound back into an `MPSolver`.
- A time limit gives `FEASIBLE` with a solution and `NOT_SOLVED` without one, as for linear models.
- An unbounded quadratic objective is reported as `OPTIMAL` with a value near 1e20.
- An unknown solver parameter gives an invalid-parameter status.

## Quadratic models

**Types**

- `Polynomial`: new common interface with `coefficients`, `constant` and `quadraticCoefficients` (keyed by an unordered pair of variable names). `Expression` extends it and has no quadratic terms.
- `QuadraticExpression`: a `Polynomial`, deliberately not an `Expression`. The linear operators return `LinearExpression`, which could not hold its terms. Keeping it separate also means CP-SAT constraints and helpers such as `maxVar` reject it at compile time.

**Operators**

- `Expression * Expression` gives a `QuadraticExpression`. Products of sums are expanded, and `x * y` and `y * x` are the same term.
- `+`, `-`, unary minus, scaling by numbers on either side, and `sum()` work between quadratic and linear expressions.
- Multiplying a `QuadraticExpression` by an expression does not compile.

**Constraints and objectives**

- `le`, `eq`, `ge`, `min`, `max` and `to` accept a `Polynomial` in the main builder, `ConstraintBuilder` and `ObjectiveBuilder`.
- `Constraint.left`, `Constraint.right` and `Objective.expression` become `Polynomial`.

**Solving**

- A model is quadratic if any quadratic coefficient is non-zero after both sides of a constraint are combined.
- The public `build()` throws for quadratic models: the `MPSolver` it returns could not hold the quadratic part.
- The solver must be `SCIP` (already the default). Any other solver throws and names SCIP.
- `solve()` creates the linear part as before, exports it, adds the quadratic parts, solves with SCIP and loads the result back, so existing accessors keep working.
- `timeLimit`, `relativeGap` and `numThreads` are passed on. An invalid model or parameter status throws with the solver's message.
- An `OPTIMAL` or `FEASIBLE` objective of magnitude 1e19 or more is reported as `UNBOUNDED`.
- `verifySolution` is skipped, because it only knows the linear part.
- `exportModelAsLpFormat()` throws for quadratic models, because it would leave out the quadratic part.

## Missing solutions

- New `Solution.hasSolution`, true for `OPTIMAL` and `FEASIBLE`.
- Without a solution, these throw `IllegalStateException`: `solutionValue`, `booleanValue`, `integerValue`, `objectiveValue`, `Objective.value`, `bestBound`, `dualValue` and `basisStatus`.
- `build()` and `solve()` reset earlier results, so an older solution is never read by mistake after a failed solve.
- `Solution.toString()` prints the status and leaves out values, like the CP-SAT DSL.
- `dualValue` and `basisStatus` also throw on integer solvers, where they currently return a meaningless value.
- If a solver returns a status that the Java API does not know (`SAT` does this for unbounded models), `solve()` throws an `IllegalStateException` that names the solver and suggests checking variable bounds.

## Breaking changes

- Results without a solution throw instead of returning `0.0`.
- Dual values on integer solvers throw.
- The declared types of `Constraint.left`, `Constraint.right` and `Objective.expression` are wider.

## Testing

- Known optima: convex, non-convex, integer, quadratic constraint, mixed quadratic and linear.
- Expansion and merging of terms, and terms that cancel out and leave a linear model.
- Infeasible, unbounded and time-limited models on SCIP, GLOP, CBC, SAT and CLP.
- `relativeGap` and `numThreads` on a quadratic model.
- README examples, `apiDump`, and an update of `CLAUDE.md`.

## Calls made while writing this

The user chose quadratics inside `solve { }` and throwing when there is no solution. Everything else above is a proposal, in particular the `Polynomial` type, dual values throwing on integer solvers, and the 1e19 limit for unbounded models.

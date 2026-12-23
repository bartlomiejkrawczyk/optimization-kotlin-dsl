# Next DSL improvements: design

Eleven improvements that bring the linear DSL level with the CP-SAT DSL and add soft constraints and ranked goals to both. Builds on the quadratic models of PR #47.

## Goals and limits

- Same names and behaviour as the CP-SAT DSL wherever a feature exists there.
- Nothing is dropped or ignored silently: a solver that cannot handle a feature is rejected with an error naming one that can.
- Existing linear models give the same results on the same solver.
- No new dependency. Breaking changes are allowed only in phase 1, before 2.0.

## Verified solver behaviour (OR-Tools 9.15, from Java)

- SCIP through `solveWithProto` solves indicator constraints (for true and false, with `<=`, `=`, `>=` and ranges, also on unbounded variables), and exact `abs`, `min` and `max`.
- An indicator holds one linear constraint and one boolean.
- Without constraints, SCIP, GLOP, CBC and SAT work. CLP returns `ABNORMAL` unless the model is empty.
- A model without an objective solves, except on CLP without constraints.
- Hints reach the exported model. With a 60 ms limit, SCIP and SAT started from the hinted solution; CBC gave the same result with and without it.

## Approaches

| Topic | Chosen | Rejected |
|---|---|---|
| `onlyIf`, `maxOf`, `minOf`, `abs` | SCIP's own constraints | Big-M: works on every solver, but needs finite bounds and gives wrong results when they are too tight |
| Explaining conflicts | Solve subsets of the constraints, halving them (QuickXplain) | Dropping one constraint at a time: simpler, but one solve per constraint |
| Ranked goals | Solve once per goal, keeping earlier results as constraints | One weighted sum: a single solve, but the weights are guesswork |
| Range constraint | One `Constraint` with two bounds | Two constraints: breaks the rule of one constraint per block |

## Phase 1: foundations

**Shared operators (11).** `ConstraintScope`, an abstract class holding `le`, `eq`, `ge` and all boolean helpers once. `SolverConfigurationBuilder` registers what they create; `ConstraintBuilder` only returns it.

**Stable solutions (10, 5).**

- `solution.value(expression)` evaluates linear and quadratic expressions, with values copied when the solve ends.
- `solution["x"]` returns the value as `Double`, as in CP-SAT, instead of the live `Variable`. **Breaking.**
- `solution.objectiveValue`, `bestBound` and `toString()` also use the copy. `x.solutionValue` keeps showing the latest solve.

**Fewer requirements (4).** Constraints and the objective become optional, as in CP-SAT. Without an objective, any valid solution is returned and `objectiveValue` throws. At least one variable is still required. For CLP, an empty constraint is added when there is none.

## Phase 2: small additions to the linear DSL

- **Ranges (7):** `x + y within 1..5` and `x within 0.5..2.5`. Empty ranges throw. `Relationship` gains `WITHIN`, and `Constraint` gains `upperBound`, set only for ranges.
- **Hints (6):** `x hint 3` and `open hint true`. The last hint wins, partial hints are allowed, and `clear()` removes them. The documentation says that only SCIP and SAT were seen to use them.

## Phase 3: conditions and exact values (SCIP only)

- **Conditions (1):** `x le 10 onlyIf open`, `x le 10 onlyIf !open`. Repeated calls add conditions, and all must be true. Works for ranges, quadratic constraints and inside named blocks.
  - Several conditions are combined into one hidden boolean.
  - A quadratic constraint is moved to a hidden variable equal to its products, and the condition applies to that variable.
- **Exact values (2):** `maxOf`, `minOf` and `abs` return a variable that always holds the exact value, not only when the objective pushes it. `maxVar`, `minVar` and `absoluteVar` stay for solvers other than SCIP, with a warning that points to the exact versions.
- Hidden variables never appear in `variables`, `toString()` or solutions.

## Phase 4: explaining conflicts (3)

- `explainInfeasibility(): List<Constraint>` in the linear DSL: a set of constraints that cannot hold together, where leaving out any one resolves that conflict.
- Works on every solver, and leaves the results of the last solve untouched.
- Returns an empty list if the model has a solution. Throws if the variable ranges alone conflict, or if `timeLimit` ends the search before a conflict is found. If the limit ends the reduction, the smallest conflict so far is returned.
- Definitions of `maxOf`, `minOf` and `abs` are never listed.

## Phase 5: soft constraints and ranked goals (both DSLs)

**Soft constraints (8).**

```kotlin
val overtime = softly(penalty = 5) { hours le 40 }
min(cost)
solve()
println(overtime.violation) // hours above 40
```

- The penalty is per unit of violation. It is added to a minimized objective and subtracted from a maximized one, so `objectiveValue` includes it. Without an objective, only the penalties are minimized.
- Supports `le`, `ge`, `eq` and `within`, with `onlyIf`. In CP-SAT, `ne` is rejected because it has no distance.
- A fixed cost per broken rule is already possible with a boolean and `onlyIf`, so it is left out.

**Ranked goals (9).**

```kotlin
rankedGoals {
    min(cost, allowedLoss = 100)
    min(lateness)
}
```

- Goals are optimized in order. Later goals may worsen an earlier one by at most `allowedLoss`, by default 0 apart from rounding.
- `solution.goalValues` lists the final value of each goal. `objectiveValue` is the first one.
- `timeLimit` covers all goals together. If it runs out, the best solution so far is returned as `FEASIBLE`.
- Penalties of soft constraints count towards the first goal.
- Setting `min` or `max` later replaces the ranked goals, and the other way round.
- In CP-SAT, all goals but the last need whole coefficients, because they become constraints.

## Calls made while writing this

Everything above is a proposal. The ones most worth checking:

1. `solution["x"]` returns a number instead of the variable.
2. The objective becomes optional, so forgetting it is no longer an error.
3. `onlyIf`, `maxOf`, `minOf` and `abs` work with SCIP only.
4. Penalties count per unit, and belong to the first ranked goal.

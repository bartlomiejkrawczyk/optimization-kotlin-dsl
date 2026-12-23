# Next DSL Improvements Implementation Plan

**Goal:** Implement all eleven improvements of the spec, in five phases that can each be reviewed and merged on their own.

**Architecture:** Translation is split into a pure step that creates the solver model and a binding step that publishes results, so conflicts and ranked goals can solve variants of a model without touching the user's variables. `QuadraticModel` grows into `ScipModel`, which holds everything `MPSolver` cannot.

**Tech Stack:** Kotlin 2.3 language level, OR-Tools 9.15, JUnit 6.

**Spec:** `docs/superpowers/specs/2026-12-23-dsl-next-steps-design.md`

## Global Constraints

- Start from `master` after PR #47 is merged. One branch and pull request per phase.
- No new dependency; `explicitApi()`; Java 17 bytecode.
- Breaking API changes only in phase 1.
- Every task: write the listed tests, see them fail, implement, run `./gradlew apiDump build`, commit.
- Every phase ends with its README examples (each also run as a test) and `CLAUDE.md`.

## Review Focus

- `onlyIf` on a constraint copied with `copy()`: the condition must be kept (Task 6).
- An operand such as `maxOf(x, x + 0)` or a single operand: must work (Task 7).
- Explaining a conflict after a successful solve: `x.solutionValue` must still hold the earlier value (Task 8).
- A later goal that is infeasible only because of rounding: return the previous solution, not `INFEASIBLE` (Task 11).
- A soft constraint that is satisfied with room to spare: its violation is 0, not negative (Task 9).

## Files

Main code is in `src/main/kotlin/io/github/bartlomiejkrawczyk/linearsolver/`, tests mirror it.

| File | Responsibility |
|---|---|
| `constraint/ConstraintScope.kt` (new) | Shared operators and boolean helpers |
| `model/LinearTranslation.kt` (new) | Builder state to `MPSolver` plus `ScipModel`, without side effects |
| `model/ScipModel.kt` (renamed from `QuadraticModel.kt`) | Quadratic parts, indicators, `abs`, `min`, `max`; solving through the proto |
| `model/ConflictSearch.kt` (new) | QuickXplain over any "is this subset infeasible?" function |
| `objective/RankedGoals.kt` (new) | Goal list and its builder, used by both DSLs |
| `constraint/SoftConstraint.kt`, `cp/CpSoftConstraint.kt` (new) | Violation access |

## Phase 1: foundations

### Task 1: Shared operators

Produces: `public abstract class ConstraintScope : OptimizerExtensions` with `internal abstract fun add(left: Polynomial, relationship: Relationship, right: Polynomial): Constraint`. Both builders extend it. The builder keeps functions that only it has, such as `Collection<BooleanVariable>.allOf()` with a registering meaning, only if the shared version does not already cover them.

- [x] Test: one parameterized test runs every operator and helper in both scopes against all boolean assignments, and checks that the builder registers exactly one constraint each
- [x] Move the code; `apiDump` must show moved members only, none lost

### Task 2: Translation without side effects

Produces: `internal class LinearTranslation(type, variables, constraints, objective, timeLimit, numThreads)` with `config`, `constraints: List<MPConstraint?>` in the order given, `quadratic` and `solve(relativeGap, tolerance)`; in the builder `private fun translate()` and `private fun bind(translation)`. Phase 4 adds parameters to `translate` for subsets. `QuadraticModel` is renamed in phase 3, when it gains other parts.

- [x] Tests: existing suite stays green; two equal constraints registered twice each get their own native handle
- [x] Implement; `translate` must not write to `Variable`, `Constraint` or `Objective`

### Task 3: Stable solutions

Produces: `Solution.value(expression: Polynomial): Double`, `Solution.get(name: String): Double`, `Solution.bestBound: Double`. `Solution` keeps its three components, because `val (status, config) = solve { }` is documented.

- [x] Tests: solve with `x le 3`, add `x le 2`, solve again: the first solution still gives 3 for `value(x)`, `["x"]`, `objectiveValue` and `toString()`, while `x.solutionValue` is 2
- [x] Tests: `value(2 * x + 1)` is 7, `value(x * x)` is 9; unknown names throw `IllegalArgumentException`; no solution throws `IllegalStateException`
- [x] Implement; update the uses of `solution["x"].integerValue` and `.solutionValue` in tests

### Task 4: Optional constraints and objective

- [x] Tests, on SCIP, GLOP, CBC, SAT and CLP: `numVar("x", 0, 3)` with `max(x)` and no constraint gives 3; a constraint without an objective gives a valid solution and `objectiveValue` throws; neither works too; no variables still throws
- [x] Replace `build should require a constraint` and `build should require an objective`
- [x] Implement; for CLP without constraints, add one unnamed constraint without terms and unlimited bounds, not visible in `constraints`

## Phase 2: small additions

### Task 5: Ranges and hints

Produces: `infix fun Polynomial.within(range: IntRange): Constraint` and `within(range: ClosedRange<Double>)` in `ConstraintScope`; `Relationship.WITHIN`; `Constraint.upperBound: Double? = null` as last constructor parameter, with `right` as lower bound; `infix fun Variable.hint(value: Number)` and `infix fun BooleanVariable.hint(value: Boolean)` in the builder.

- [ ] Tests for ranges: minimum and maximum of `x + y within 1..5` are 1 and 5; `0.5..2.5`; quadratic `x * x within 4..9` gives 2 and 3 for `x >= 0`; `5..1` and NaN bounds throw; prints as `1 <= x + y <= 5`
- [ ] Tests for hints: on the hard model of `SolverConfigurationBuilderTest`, solve for 1 s, hint the result, solve again with a 60 ms limit: SCIP and SAT are at least as good as the hint; hinting only some variables works; a hint for an undeclared variable throws; also with a quadratic model
- [ ] Implement with `MPSolver.setHint`, which `exportModelToProto` carries over

## Phase 3: conditions and exact values

### Task 6: `onlyIf`

Produces: `public interface BooleanLiteral : Expression`, implemented by `BooleanVariable` and its negation; `operator fun BooleanLiteral.not(): BooleanLiteral`; `Constraint.conditions: List<BooleanLiteral> = emptyList()` as constructor parameter; `infix fun Constraint.onlyIf(condition: BooleanLiteral): Constraint`, which returns the same object, so that blocks accept it.

Translation in `ScipModel`: with several conditions, a hidden boolean `z >= sum(conditions) - (n - 1)` becomes the indicator. For quadratic constraints, a hidden free variable `t` equals the expression, and the indicator limits `t`.

- [ ] Tests: compare with brute force over all values of two conditions, negated or not, for `le`, `eq`, `ge` and `within`; quadratic; in a named block; on unbounded variables; kept by `copy()`; GLOP, CBC and SAT throw and name SCIP; `toString()` ends with `only if a and !b`
- [ ] Implement

### Task 7: `maxOf`, `minOf`, `abs`

Produces: `maxOf(vararg Expression): NumericVariable`, the same for `Iterable`, `minOf` alike, `abs(Expression): NumericVariable`, all in `SolverConfigurationBuilder`. Operands that are not plain variables get a hidden variable. Constants use the constant field of the native constraint.

- [ ] Tests: each function both minimized and maximized, for example `maxOf` of ranges 1..4 and 2..9 gives 2 and 9; negative values; constants; one operand; the same operand twice; no operands throw; on unbounded variables; combined with `onlyIf`
- [ ] Implement; add the warning to `maxVar`, `minVar` and `absoluteVar`

## Phase 4: explaining conflicts

### Task 8: `explainInfeasibility`

Produces: `internal fun <T> findConflict(items: List<T>, infeasible: (List<T>) -> Boolean): List<T>` and `SolverConfigurationBuilder.explainInfeasibility(): List<Constraint>`.

QuickXplain, with `background` known to be needed or not yet ruled out:

```kotlin
fun search(background: List<T>, changed: Boolean, candidates: List<T>): List<T> {
    if (changed && infeasible(background)) return emptyList()
    if (candidates.size == 1) return candidates
    val (first, second) = candidates.chunked((candidates.size + 1) / 2)
    val fromSecond = search(background + first, true, second)
    val fromFirst = search(background + fromSecond, fromSecond.isNotEmpty(), first)
    return fromFirst + fromSecond
}
```

Subsets are translated without an objective, so an unbounded one cannot be mistaken for infeasible. When the time limit is reached, stop and return the smallest subset proven infeasible so far.

- [ ] Tests for `findConflict`, without a solver: random conflicts of 1 to 5 among 100 items are found exactly, with fewer than 100 calls for a conflict of 2
- [ ] Tests on SCIP, GLOP, CBC, SAT and CLP: `x le 1` and `x ge 2` among 50 harmless constraints; feasible model gives an empty list; conflicting variable ranges throw; earlier results stay readable; quadratic and conditional constraints on SCIP; definitions are not listed; a very short time limit throws
- [ ] Implement

## Phase 5: soft constraints and ranked goals

### Task 9: Soft constraints in the linear DSL

Produces: `fun softly(penalty: Number, name: String? = null, block: ConstraintBuilder.() -> Constraint): SoftConstraint` and `SoftConstraint(constraint) { val violation: Double }`. One hidden variable `>= 0` per side that can be violated. The penalties are kept apart from `objective` and joined in `translate`, so the order of `softly` and `min` does not matter.

- [ ] Tests: `hours le 40` with 45 needed gives violation 5 and adds 25 to a minimized objective, and subtracts it from a maximized one; `ge`, `eq` in both directions, `within`; satisfied gives 0; `softly` before and after `min`; without an objective; with `onlyIf`; on GLOP; penalty 0, negative or infinite throws
- [ ] Implement

### Task 10: Soft constraints in CP-SAT

Produces: `CpModelBuilder.softly(penalty: Number, name: String? = null, block: () -> CpConstraint): CpSoftConstraint { val violation: Long }`. `CpLinearConstraint` and range constraints keep their operands internally, so that `softly` can replace the hard constraint with a relaxed one. The range of the violation comes from `bounds()`.

- [ ] Tests: the cases of Task 9 against brute force; fractional penalty; `ne`, `noOverlap` and blocks with several constraints throw and leave the model unchanged; a relaxed constraint is not listed by `explainInfeasibility()`
- [ ] Implement

### Task 11: Ranked goals in both DSLs

Produces: `fun rankedGoals(block: RankedGoalsBuilder.() -> Unit)` in both builders, with `min(expression, allowedLoss: Number = 0)` and `max(...)`; `goalValues: List<Double>` on `Solution` and `CpSolution`.

For each goal: solve; stop if the status is not `OPTIMAL`; otherwise limit the goal to its value plus `allowedLoss`, and hint the solution to the next solve. The linear DSL adds a rounding margin of `1e-6 * max(1, |value|)`; CP-SAT is exact.

- [ ] Tests in both DSLs: cost before lateness and the reverse give different known results; `allowedLoss` trades as expected; `min` followed by `max`; one goal equals plain `min`; no goals throw; infeasible at the first goal; time limit during the second goal gives `FEASIBLE` with the first goal's solution; soft penalties count in the first goal; replacing with `min` and back; CP-SAT rejects fractions in all but the last goal
- [ ] Implement

## Order and size

Phase 1 comes first, because it contains the breaking changes and the groundwork. Phases 2 and 3 are independent of each other. Phase 4 needs Task 2, and phase 5 needs Tasks 2, 3 and 5. The largest tasks are 6, 10 and 11.

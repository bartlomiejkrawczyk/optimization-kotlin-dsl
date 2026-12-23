# CP-SAT support: design

## Intent

Let users model scheduling and placement problems in the same Kotlin style the library already offers for linear problems. These need intervals, no-overlap and conditional rules, which the `MPSolver`-based DSL cannot express.

**Success:** a job-shop schedule and a 2D packing problem each read close to how one would describe them, and existing users notice no change.

## Goals

- A CP-SAT builder with integer and boolean variables, scheduling, placement and conditional rules.
- Reuse the existing expression syntax (`+`, `*`, `sum`, `le`, `ge`, `eq`).
- Mistakes surface as clear Kotlin errors, never as native crashes or silently wrong models.

## Non-goals

Rotated rectangles, routing/circuit, automaton, reservoir and table constraints; nonlinear solvers; moving a model between the linear and CP builders automatically; changes to the existing linear API.

## Constraints

- No new dependency: CP-SAT is in the bundled `ortools-java`.
- Additive public API only (`apiDump` must show no removals). Java 17 bytecode, `explicitApi()`.

## Approaches

| | Trade-off |
|---|---|
| **A. Separate builder sharing expressions (chosen)** | Wrong combinations do not compile and nothing breaks, at the cost of a second builder |
| B. CP-SAT as another `SolverType` | One-line solver switch, but `noOverlap` would fail at runtime on other solvers, and `Variable`, `Constraint` and `Solution` expose `MPSolver` types, so the API would break |
| C. Helpers over `CpModel` | Least work, but none of the existing syntax |

Chosen by the project owner, because scheduling models depend on features linear solvers lack.

## Design

New package `io.github.bartlomiejkrawczyk.linearsolver.cp`. As in the linear DSL, the builder collects a Kotlin model and `build()` translates it in one step.

### Entry points

`cpSolve { }` runs the block, solves and returns a `CpSolution`. `cpOptimize { }` returns the block's own value; the caller calls `solve()` inside it.

### Variables

- `intVar("x", 0..10)` (bounds are required) and `boolVar("b")`. Names are optional and must be unique.
- `tensorIntVar` / `tensorBoolVar` / `vector*` variants returning `NamedTensor`, for example worker × task assignments.
- `CpVariable` implements `Expression`, but not `Variable`, which exposes `MPVariable`. All operators work through the `Expression` overloads.
- `!b` is the negation of a boolean and can be used wherever a boolean can.
- Ranges accept `IntRange` or `LongRange`; values are `Long`.

### Constraints

Each registers immediately.

- Linear: `le`, `ge`, `eq`, `ne`.
- Conditional: `(end le 12) onlyIf rush`, also with several conditions, all of which must hold. Only linear constraints have `onlyIf`, so unsupported uses do not compile.
- Boolean: `a implies b`, `exactlyOne`, `atMostOne`, `atLeastOne`.
- `allDifferent(...)`.
- `maxOf`, `minOf`, `abs`, `product` return an integer variable equal to the result in every solution, not only when optimized. Its bounds are derived from the operands; overflow is an error.
- `"name" { ... }` names every constraint registered inside. Unlike the linear DSL's block, nothing in it is dropped.

Constraint coefficients and constants must be whole numbers no larger than 2^53. Anything else throws where the constraint is written. Objectives may have fractional coefficients.

### Scheduling and placement

```kotlin
val cut = interval("cut", start = 0..100, duration = 4)
val soak = interval("soak", start = 0..100, duration = 2..6)
val extra = optionalInterval("extra", start = 0..100, duration = 3)
noOverlap(cut, soak, extra)
cumulative(capacity = 5, cut to 2, soak to 4)

val a = rectangle("a", x = 0..20, y = 0..10, width = 5, height = 3)
val b = optionalRectangle("b", x = 0..20, y = 0..10, width = 4, height = 6)
noOverlap2D(a, b)
```

- `start`, `x` and `y` are the allowed **starting positions**, not the container. To keep a rectangle in a container of width 20, add `a.xEnd le 20`.
- Intervals expose `start`, `duration`, `end` as expressions; rectangles expose `x`, `y`, `xEnd`, `yEnd`. Optional ones add the boolean `present`, which the caller may supply. Absent items are ignored by no-overlap and capacity rules, but **not** by linear constraints on their `start` or `end`; use `onlyIf item.present` there.
- Builder note: CP-SAT interval arguments must be affine in one variable, so a variable duration needs its own end variable tied by a linear constraint.

### Objective and solving

- `min(expr)` / `max(expr)`; the last one wins. It is optional: without one, any valid solution is returned. Constraints are optional too.
- `timeLimit: Duration?`, `numThreads: Int?`, `x hint 5`, and `parameters { }` for raw `SatParameters`.
- `onSolution { }` receives a snapshot of each improving solution and can call `stop()`. If the callback throws, the search stops and the exception is rethrown from `solve()`, so it never crosses native code.

### Results

- `CpSolution`: `status`, `optimal`, `hasSolution`, `objectiveValue`, `bestBound`, `solution["x"]`, `solution.value(expr)`, readable `toString()`.
- After `solve()`, `x.solutionValue`, `b.booleanValue` and `cut.startValue` / `endValue` / `isPresent` work directly. Solving again replaces them.
- Reading values without a solution throws, as does reading the start or end of an absent item.
- `INFEASIBLE` and `UNKNOWN` (time ran out) are normal results. `MODEL_INVALID` throws with CP-SAT's validation message.
- Undeclared variables are rejected when building.

## Testing

- Compare each constraint with brute force over small domains, as the existing truth-table tests do.
- Maximize and minimize each of `maxOf`, `minOf`, `abs`, `product`, to prove they are tight.
- End to end: the FT06 job shop (known optimum 55), a small packing problem and a shift assignment.
- Error paths: infeasible, time limit, fractional coefficient, undeclared variable, throwing callback.
- Use one thread and a fixed seed wherever a specific solution matters.

## Documentation

README examples for scheduling and placement; `CLAUDE.md` architecture section.

## Left to the builder

Internal class layout, how auxiliary variables are named, and `toString()` formatting.

# Full CP-SAT coverage: design

Extends `2026-12-23-cp-sat-design.md`; its principles still hold: immediate registration, clear Kotlin errors, no new dependency. Cleanup of the linear DSL and the release follow separately.

## Verified solver behaviour (OR-Tools 9.15)

- Every constraint type honours enforcement literals, so `onlyIf` moves from linear constraints to all constraints.
- Divisors must not include 0, and modulo divisors must be positive. Division truncates toward zero.
- `sufficientAssumptionsForInfeasibility` works with any thread count but is not minimal once an objective is present.

## Constraints and values

| DSL | CP-SAT |
|---|---|
| `intVar("x", values = listOf(1, 3, 7))`, `x within 1..5`, `x oneOf listOf(2, 4)` | domains |
| `x le 5 iff b` | the constraint in both directions |
| `allOf`, `noneOf`, `xor` (an odd number is true) | bool_and, bool_xor |
| `element(index, values)` | element |
| `quotient(a, b)`, `remainder(a, b)` | int_div, int_mod |
| `allowedCombinations`, `forbiddenCombinations` | table |
| `inverse(a, b)` | inverse |
| `automaton(values, start, accepting) { transition(from, value, to) }` | automaton |
| `circuit(arcs)`, `multipleCircuit(depot, arcs)`, `arcsBetween(nodes)` | circuit, routes; nodes can be any objects |
| `reservoir(levels, initial, events)` | reservoir |
| `cumulative` with expressions as capacity and demands | cumulative |

## Scheduling and placement

- `flexibleInterval("weld", start, durations = mapOf("robot" to 3, "manual" to 6))`: runs on exactly one option. `weld["robot"]` is an optional interval for that machine's `noOverlap`; `weld.selected` is the choice.
- `sequence(intervals) { from, to -> setupTime }`: no overlap, plus setup time between **consecutive** tasks. `follows(a, b)` is a boolean, for setup costs; `order` is the resulting order.
- `task.avoid(12..<13)`: the task may not occupy these units, for breaks and closing times. Tasks do not pause across a break.
- `rectangle(..., rotatable = true)`: may turn by 90 degrees; `rotated`, `width` and `height` are usable in constraints.

## Search and results

- `explainInfeasibility()`: a minimal set of constraints that cannot hold together, found with assumptions and then shrunk one at a time.
- `allSolutions(limit)`: every solution of a model without an objective, and whether the list is complete.
- `decisionStrategy`, `relativeGap`, `onLog`, and `solution.statistics`.

## Left out

Tasks that pause during breaks, and 3D placement: CP-SAT has no direct support for either. `addMapDomain` is covered by `iff`. A best-bound callback: `CpSolver.setBestBoundCallback` crashes the JVM in OR-Tools 9.15, also from plain Java ("Bad global or local ref passed to JNI"). Reconsider it after an OR-Tools upgrade.

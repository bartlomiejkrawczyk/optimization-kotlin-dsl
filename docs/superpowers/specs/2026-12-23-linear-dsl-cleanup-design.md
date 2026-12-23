# Linear DSL cleanup: design

Removes surprises from the linear DSL before 2.0, and adds the search limits that CP-SAT already has.

| Before | Now | Breaking |
|---|---|---|
| `constraint { }` and `"name" { }` silently drop all constraints but the last | They throw `IllegalArgumentException`, listing the lost constraints | Yes |
| `sum()` of nothing throws | Returns 0 | No |
| `avg()` of nothing throws `UnsupportedOperationException` | Throws `IllegalArgumentException` with a clear message | Exception type only |
| `subTensor` passes only the remaining keys to `defaultValueProvider` | Passes the keys of all original dimensions | Yes |
| `NamedTensor.kt` ships a demo `main()` | Removed | Only for callers of it |
| No search limits | `timeLimit` and `relativeGap` | No |

## Approaches for blocks with several constraints

- **Throw (chosen by the user):** nothing changes silently for people upgrading.
- Register all of them, as in the CP-SAT DSL: consistent, but changes the results of existing models without notice.

## Notes

- `ConstraintBuilder` records what it creates; anything other than the block's result counts as lost.
- OR-Tools reads a limit of 0 ms as no limit, so shorter limits are rounded up to 1 ms.
- If the time limit ends the search, the status is `FEASIBLE` with a solution and `NOT_SOLVED` without one (checked with SCIP, GLOP and CBC).

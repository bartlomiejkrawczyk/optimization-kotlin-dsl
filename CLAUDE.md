# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Overview

Published Kotlin library (`io.github.bartlomiejkrawczyk:optimization-kotlin-dsl`) wrapping Google OR-Tools in two DSLs: `MPSolver` for LP, IP, MIP and quadratic problems, and CP-SAT (package `cp`) for scheduling and placement. Built with a JDK 25 toolchain, but the published bytecode and JDK API are limited to Java 17 for consumers. Kotlin API and language version are pinned to 2.3, below the compiler plugin version, so newer language features are unavailable.

## Commands

```bash
./gradlew build                                  # compile, test and apiCheck (what CI runs)
./gradlew test                                   # tests only
./gradlew test --tests '*NamedTensorTest'        # one class
./gradlew test --tests '*MixedIntegerProblemTest.optimization problem should be optimal'  # one test
./gradlew apiCheck                               # compare the public API with api/*.api
./gradlew apiDump                                # regenerate api/*.api after an intended API change
```

There is no linter or formatter configured.

Credentials (`GITHUB_ACTOR`, `GITHUB_TOKEN`, and for publishing `GPG_*` and `OSSRH_*`) are read from environment variables, falling back to Gradle properties. Pushing a `vX.Y.Z` tag publishes to GitHub Packages and Maven Central, with the version taken from the tag.

## Public API constraints

- `explicitApi()` is on: every public declaration in `src/main` needs an explicit `public` modifier and return type.
- The binary-compatibility validator fails `build` if the public API differs from `api/optimization-kotlin-dsl.api`. Run `apiDump` and commit the result with the change.
- Overloads that take varargs, arrays or iterables often clash on the JVM; existing code resolves this with `@JvmName`.

## Architecture

The linear DSL first collects a plain Kotlin model, then translates it to OR-Tools in one step:

1. **Entry points** (`OptimizerDSL.kt`): `solve { }` runs the block, then builds, solves and returns a `Solution`. `optimize { }` only runs the block and returns its value, so the caller must call `solve()` inside it. This allows reading `solutionValue`s or solving repeatedly within the block.
2. **Collection** (`model/SolverConfigurationBuilder.kt`): the DSL receiver, holding mutable `variables`, `constraints` and a single `objective` (the last one set wins).
3. **Translation** (`model/LinearTranslation.kt`): the only place that loads the native libraries and creates `MPSolver` objects. It never changes the model it is given. A new variable type must be handled in its `when`.
4. **Binding** (`SolverConfigurationBuilder.bind()`): writes the native handles back into the model (`Variable.variable`, `Constraint.constraint`, `Objective.objective`), only after `build()` or a solve with a solution. `solutionValue`, `dualValue` and similar throw while the handles are missing, because OR-Tools would return 0.

`Solution` copies its values, so it survives later changes and solves; variables show the latest solve.

**Expressions** (`expression/`): `Expression` is a map of `VariableName` to coefficient plus a constant. `Variable` and `Parameter` (coefficient × variable) override the operators to avoid building a `LinearExpression` where possible, so operator changes usually have to be made in all of them. Operators with a `Number` on the left live in `OptimizerExtensions`, which all DSL builders implement. Variables are identified by name, so names must be unique within a builder.

**Quadratic models**: `Expression * Expression` gives a `QuadraticExpression`. It shares only `Polynomial` with `Expression`, so linear-only code rejects it at compile time instead of dropping its products. Constraints and objectives accept any `Polynomial`.

**SCIP-only parts** (`model/ScipModel.kt`): `MPSolver` cannot hold products, conditions (`onlyIf`) or exact `maxOf`, `minOf` and `abs`. `ScipModel` keeps them, joins them with the exported linear part in `solve()`, and loads the result back. The public `build()` and LP export throw for such models, and other solvers are rejected. Its hidden helper variables are numbered after the declared ones and must not leave the class.

**Soft constraints**: `softly` keeps its constraint apart from `constraints`. `LinearTranslation` relaxes it with hidden variables for the violation and adds their cost to the native objective, so neither shows up in the model of the user. In CP-SAT, `softly` replaces the registered constraint with a relaxed definition, using `CpConstraint.limits`; set that for new constraints that limit an expression to a range.

**Ranked goals**: `rankedGoals` solves once per goal and turns the result of each into a limit for the next (`solveRanked()` in the linear DSL, `solve()` in CP-SAT). Penalties belong to the first goal, so the variables for violations can be too large after later goals: compute violations from the real values, as `LinearTranslation.violations()` and `CpSoftConstraint.tighten` do.

**Explaining conflicts**: `explainInfeasibility()` solves parts of the constraints with `findConflict` (`model/ConflictSearch.kt`). It translates without binding, so earlier results stay readable.

**Constraint scopes**: the operators `le`, `eq`, `ge` and the boolean helpers (`and`, `or`, `nOf`, …) live once in `ConstraintScope`, and act through its `add`:

- In `SolverConfigurationBuilder` it registers the constraint immediately.
- In `ConstraintBuilder` (inside `constraint { }` or `"name" { }`) it only creates a `Constraint`; the block's return value is registered, and creating any other constraint in the block throws. New helpers must therefore create exactly one constraint, through `le`, `eq` or `ge`.

`Expression.to(Goal)` is still defined in both the main builder and `ObjectiveBuilder`.

**Tensors** (`tensor/NamedTensor.kt`): nested maps indexed by named keys, used both for data (with `defaultValueProvider` for missing cells) and for variables created by `vector*Var` / `tensor*Var`. `subTensor` slices, using the `wildcard` key to keep a dimension.

## CP-SAT (`cp/`)

`cpSolve { }` / `cpOptimize { }` run on `CpModelBuilder`, which is separate from the linear builder and shares only `Expression`, `OptimizerExtensions` and `NamedTensor`. Differences worth knowing:

- `CpVariable` implements `Expression` but not `Variable`, which exposes `MPVariable`.
- There is no `ConstraintBuilder`: every constraint registers immediately, and `"name" { }` only names what is registered inside it.
- Each `CpConstraint` holds a lambda that adds it to the native model through `CpTranslation`, so a new constraint only needs a builder function.
- Expressions store `Double`, but CP-SAT needs `Long`. Pass constraint operands through `requireWhole` and numbers through `requireExact`.
- `maxOf`, `minOf`, `abs` and `product` create a variable whose range is derived with `bounds()`; too narrow a range silently excludes valid solutions.
- Interval arguments, `allDifferent` and products accept only one variable per argument; `affine()` introduces a helper variable when needed.
- Every constraint type supports `onlyIf`. Constraints that only compute a helper variable go through `define`, which hides them from `explainInfeasibility()`; use it only if they can never exclude a solution.
- Code called from native threads must go through `CallbackGuard`, because exceptions must not reach native code.
- `CpSolver.setBestBoundCallback` crashes the JVM in OR-Tools 9.15, even from plain Java, so it is not offered.

## Native code hazards

Native variables, constraints and objectives become dangling pointers when Java collects their `MPSolver`. `LinearTranslation` keeps the solver alive while any of them is reachable; do the same for new kinds of handles.

OR-Tools does not guard against misuse: `verifySolution` without a solution segfaults the JVM, and null variables are silently ignored, HiGHS ignores quadratic objectives, PDLP ignores integrality, and SCIP reports unbounded quadratic objectives as optimal with a value near 1e20. Validate on the Kotlin side before calling into it.

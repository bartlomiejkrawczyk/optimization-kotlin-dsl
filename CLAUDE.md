# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Overview

Published Kotlin library (`io.github.bartlomiejkrawczyk:optimization-kotlin-dsl`) wrapping the Google OR-Tools `MPSolver` in a DSL for LP, IP and MIP problems. Built with a JDK 25 toolchain, but the published bytecode and JDK API are limited to Java 17 for consumers. Kotlin API and language version are pinned to 2.3, below the compiler plugin version, so newer language features are unavailable.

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

The DSL first collects a plain Kotlin model, then translates it to OR-Tools in one step:

1. **Entry points** (`OptimizerDSL.kt`): `solve { }` runs the block, then builds, solves and returns a `Solution`. `optimize { }` only runs the block and returns its value, so the caller must call `solve()` inside it. This allows reading `solutionValue`s or solving repeatedly within the block. The build/solve/verify sequence is duplicated in the top-level `solve` and `SolverConfigurationBuilder.solve()`.
2. **Collection** (`model/SolverConfigurationBuilder.kt`): the DSL receiver, holding mutable `variables`, `constraints` and a single `objective` (the last one set wins).
3. **Translation** (`SolverConfigurationBuilder.build()`): the only place that loads the native libraries and creates `MPSolver` objects. It writes the native handles back into the model (`Variable.variable`, `Constraint.constraint`, `Objective.objective`); `solutionValue`, `dualValue` and similar throw until then. A new variable type must be handled in its `when`.

**Expressions** (`expression/`): `Expression` is a map of `VariableName` to coefficient plus a constant. `Variable` and `Parameter` (coefficient × variable) override the operators to avoid building a `LinearExpression` where possible, so operator changes usually have to be made in all of them. Operators with a `Number` on the left live in `OptimizerExtensions`, which all DSL builders implement. Variables are identified by name, so names must be unique within a builder.

**Constraint scopes**: the operators `le`, `eq`, `ge` and the boolean helpers (`and`, `or`, `nOf`, …) exist twice, with different semantics:

- In `SolverConfigurationBuilder` they register the constraint immediately.
- In `ConstraintBuilder` (inside `constraint { }` or `"name" { }`) they only create a `Constraint`; just the block's return value is registered, so earlier expressions in the block are silently dropped.

Keep both versions in sync when adding a helper. `Expression.to(Goal)` is likewise defined in both the main builder and `ObjectiveBuilder`.

**Tensors** (`tensor/NamedTensor.kt`): nested maps indexed by named keys, used both for data (with `defaultValueProvider` for missing cells) and for variables created by `vector*Var` / `tensor*Var`. `subTensor` slices, using the `wildcard` key to keep a dimension.

## Known pitfall

`build()` copies only the objective's coefficients to the solver, not its constant term, so `min(x + 5)` reports an objective value without the 5.

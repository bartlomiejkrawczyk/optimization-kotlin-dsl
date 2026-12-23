# Optimization Kotlin DSL

![](https://github.com/bartlomiejkrawczyk/optimization-kotlin-dsl/actions/workflows/build.yml/badge.svg)
[![License: MIT](https://img.shields.io/badge/License-MIT-green.svg)](https://opensource.org/licenses/MIT)
[![Maven Central](https://img.shields.io/maven-central/v/io.github.bartlomiejkrawczyk/optimization-kotlin-dsl)](https://search.maven.org/artifact/io.github.bartlomiejkrawczyk/optimization-kotlin-dsl)

> A concise Kotlin DSL wrapper for Google's [OR-Tools](https://developers.google.com/optimization) Linear and Mixed Integer Programming Solver.

## Overview

**Optimization Kotlin DSL** is a expressive Kotlin Domain-Specific Language (DSL) for defining and
solving optimization problems using [Google OR-Tools](https://developers.google.com/optimization).  
It simplifies model creation by providing idiomatic Kotlin syntax while supporting:

- Linear Programming (LP)
- Integer Programming (IP)
- Mixed Integer Programming (MIP)
- Quadratic objectives and constraints, with continuous or integer variables
- Constraint Programming (CP-SAT) for scheduling, placement and assignment

Inspired by [`io.justdevit:simplex-kotlin-dsl`](https://github.com/temofey1989/simplex-kotlin-dsl), this library extends
its concept to cover a wider range of solver types.

## Example Usage

```kotlin
val (status, config) = optimize {
    solver(SolverType.SCIP_MIXED_INTEGER_PROGRAMMING)

    val x = intVar("x")
    val y = numVar("y")
    val z = boolVar("z")

    // OBJECTIVE
    x * 2 + y * 3 + 4 * z to Goal.MAX

    // CONSTRAINTS
    x + y le 3
    y - 1 le 2

    5 * y eq (x + 3) * 2

    val variables = listOf(x, y, z)

    for (variable in variables) {
        variable le 1.5
    }

    variables.sum() le y
    
    solve()
}

println("OBJECTIVE")
println("Optimal objective value = ${config.objective.value()}")

println("VARIABLES")
config.variables.forEach { variable ->
    println("${variable.name()} = ${variable.solutionValue()}")
}
````

**Output:**

```kotlin
OBJECTIVE
Optimal objective value = 4.3999999999999995
VARIABLES
x = -1.0
y = 0.7999999999999999
z = 1.0
```

### Flow Network

```kotlin
val (status, config) = optimize {
    solver(SolverType.GLOP_LINEAR_PROGRAMMING)

    val totalCost = numVar("totalCost", lowerBound = 0.0)
    val flows = tensorNumVar(
        tensorKeys = listOf(nodes, nodes),
        namePrefix = "flow",
        lowerBound = 0,
    )

    min {
        totalCost
    }

    "total cost constraint" {
        totalCost eq nodes.flatMap { f ->
            nodes.map { t ->
                costTensor[f, t] * flows[f, t]
            }
        }.sum()
    }

    "initial flow constraint" {
        nodes.map { z -> flows["s", z] }.sum() eq fGiven
    }

    for (v in nodesWithout) {
        "Kirchhoff's law constraint - $v" {
            nodes.map { z -> flows[v, z] }.sum() eq
                    nodes.map { u -> flows[u, v] }.sum()
        }
    }

    for (f in nodes) {
        for (t in nodes) {
            "max flow constraint - $f $t" {
                flows[f, t] le capacityMinCostTensor[f, t]
            }
        }
    }
    
    solve()
}
```

Each constraint block holds exactly one constraint. A block that creates more throws an error, because only the last one
would be registered.

### Ranges

`x + y within 1..5` and `x within 0.5..2.5` limit a value from both sides in one constraint.

### Conditions and exact values

`onlyIf` applies a constraint only when a boolean is true. `maxOf`, `minOf` and `abs` create a variable that always has
the exact value. They need the SCIP solver, which is the default.

```kotlin
val solution = solve {
    val north = numVar("north", lowerBound = 0, upperBound = 100)
    val south = numVar("south", lowerBound = 0, upperBound = 100)
    val open = boolVar("open") // whether the north warehouse is open

    north eq 0 onlyIf !open
    north ge 20 onlyIf open
    north + south eq 90
    abs(north - south) le 30

    min(2 * north + 3 * south + 40 * open)
}
println(solution["north"]) // about 60
```

On other solvers, `maxVar`, `minVar` and `absoluteVar` are available, but they are only exact when the objective pushes
them towards the right value.

### Soft constraints

A soft constraint may be violated, but every unit costs a penalty. The cost is part of the objective.

```kotlin
optimize {
    val hours = numVar("hours", lowerBound = 0)
    val temps = numVar("temps", lowerBound = 0)
    hours + temps ge 45

    val overtime = softly(penalty = 5) { hours le 40 }
    min(20 * hours + 28 * temps)
    solve()

    println(overtime.violation) // about 5
}
```

The CP-SAT DSL has `softly` as well.

### Ranked goals

Several goals can be optimized in order of importance. Each later goal keeps the results of the ones before it, except
for the loss you allow. This also works in the CP-SAT DSL.

```kotlin
val solution = solve {
    val express = intVar("express", lowerBound = 0, upperBound = 10)
    val cost = 200 + 30 * express
    val lateness = 40 - 4 * express

    rankedGoals {
        min(cost, allowedLoss = 100) // spend at most 100 more than necessary
        min(lateness)                // to be as early as possible
    }
}
println(solution.goalValues) // about [290.0, 28.0]
```

The model is solved once for each goal, and `timeLimit` covers all of them together.

### Search limits and hints

Large integer problems can take very long to solve to proven optimality. Both limits also exist in the CP-SAT DSL.

```kotlin
val solution = solve {
    timeLimit = 30.seconds // FEASIBLE if it ends the search, or NOT_SOLVED if nothing was found
    relativeGap = 0.05     // accept a solution within about 5% of the best possible value

    // variables, constraints and objective
}
```

A known good solution can speed up large integer problems. SCIP and SAT start from it; other solvers may ignore it.

```kotlin
trucks hint 12
warehouseOpen hint true
```

### Quadratic models

Variables and linear expressions can be multiplied with each other. This needs the SCIP solver, which is the default.

```kotlin
val solution = solve {
    val width = numVar("width", lowerBound = 0)
    val height = numVar("height", lowerBound = 0)

    "area" { width * height ge 16 }
    min(2 * width + 2 * height)
}
if (solution.hasSolution) println(solution.objectiveValue) // about 16
```

Products of more than two variables are not supported, nor are dual values and LP export of quadratic models.
In the CP-SAT DSL, use `product` instead.

### Reading a solution

A solution evaluates any expression, and keeps its values when the model is changed and solved again.
Variables such as `x.solutionValue` always show the latest solve.

```kotlin
optimize {
    val x = intVar("x", lowerBound = 0, upperBound = 3)
    max(x)
    val first = solve()

    x le 2
    solve()
    println(first["x"])            // 3.0
    println(first.value(2 * x + 1)) // 7.0
    println(x.solutionValue)       // 2.0
}
```

Constraints and the objective are optional. Without an objective, any solution that satisfies the constraints is returned.

### Models without a solution

Check `solution.hasSolution` before reading values. Without a solution, `objectiveValue`, `solutionValue` and similar
throw an `IllegalStateException`.

`explainInfeasibility()` finds a small set of constraints that cannot hold together. It works with every solver, and
also exists in the CP-SAT DSL.

```kotlin
optimize {
    val trucks = intVar("trucks", lowerBound = 0)
    "budget" { 3 * trucks le 10 }
    "demand" { trucks ge 4 }
    "parking" { trucks le 20 }
    min(trucks)

    if (!solve().hasSolution) explainInfeasibility().forEach { println(it) }
    // budget: 3 trucks <= 10
    // demand: trucks >= 4
}
```

### Scheduling (CP-SAT)

`cpSolve` and `cpOptimize` use Google's CP-SAT solver. All variables are integers with a limited range.

```kotlin
cpOptimize {
    val cut = interval("cut", start = 0..100, duration = 4)
    val weld = interval("weld", start = 0..100, duration = 3)
    val paint = optionalInterval("paint", start = 0..100, duration = 5)
    val rush = boolVar("rush")

    noOverlap(cut, weld, paint)
    weld.start ge cut.end
    paint.start ge weld.end onlyIf paint.present
    paint.present eq 1 onlyIf !rush

    min(maxOf(cut.end, weld.end) + 10 * rush)
    timeLimit = 10.seconds
    solve()

    println("weld runs from ${weld.startValue} to ${weld.endValue}") // 4 to 7
    println("paint is included: ${paint.isPresent}") // true
}
```

Use `cumulative(capacity = 5, cut to 2, weld to 4)` when tasks share a limited resource.

### Placement (CP-SAT)

```kotlin
val solution = cpSolve {
    // x and y are the allowed positions of the lowest corner, not the container.
    val a = rectangle("a", x = 0..20, y = 0..10, width = 5, height = 3)
    val b = rectangle("b", x = 0..20, y = 0..10, width = 4, height = 6)
    noOverlap2D(a, b)

    // Smallest container width when the height is limited to 6
    a.yEnd le 6
    b.yEnd le 6
    min(maxOf(a.xEnd, b.xEnd))
}
println(solution.objectiveValue) // 9.0
```

Absent optional items are ignored by `noOverlap`, `cumulative` and `noOverlap2D`, but other constraints on them
still apply unless limited with `onlyIf item.present`.

### Choosing machines, with setup times and breaks (CP-SAT)

```kotlin
cpOptimize {
    val durations = mapOf("robot" to 3, "manual" to 6)
    val jobs = listOf("red-1", "blue-1", "red-2").map { flexibleInterval(it, start = 0..40, durations = durations) }

    // Changing the color on the robot takes 2 units, but only between consecutive jobs.
    fun color(item: CpInterval) = item.name.substringBefore("-")
    sequence(jobs.map { it["robot"] }) { from, to -> if (color(from) == color(to)) 0 else 2 }
    noOverlap(jobs.map { it["manual"] })

    for (job in jobs) job.avoid(8..<10) // break

    min(maxOf(jobs.map { it.end }))
    solve()
    for (job in jobs) println("${job.name}: ${job.selected} from ${job.startValue}")
}
```

### Explaining why there is no solution (CP-SAT)

```kotlin
cpOptimize {
    val paint = interval("paint", start = 0..24, duration = 5)
    "opening hours" { paint.end le 16 }
    "delivery" { paint.start ge 13 }
    paint.start ne 3

    if (!solve().hasSolution) explainInfeasibility().forEach { println(it) }
    // opening hours: paint.start + 5 <= 16
    // delivery: paint.start >= 13
}
```

### Shortest round trip (CP-SAT)

```kotlin
val distances = mapOf(setOf("A", "B") to 4, setOf("B", "C") to 3, setOf("A", "C") to 5)
val solution = cpSolve {
    val arcs = arcsBetween(listOf("A", "B", "C"))
    circuit(arcs)
    min(arcs.map { distances.getValue(setOf(it.from, it.to)) * it.used }.sum())
}
println(solution.objectiveValue) // 12.0
```

### CP-SAT overview

| Topic | Functions |
|---|---|
| Linear | `le`, `ge`, `eq`, `ne`, `within`, `oneOf` |
| Conditions | `onlyIf` on any constraint, `iff` on linear ones |
| Soft constraints | `softly` with `le`, `ge`, `eq` or `within` |
| Goals | `min`, `max`, `rankedGoals` |
| Boolean | `implies`, `allOf`, `noneOf`, `exactlyOne`, `atMostOne`, `atLeastOne`, `xor` |
| Derived values | `maxOf`, `minOf`, `abs`, `product`, `quotient`, `remainder`, `element` |
| Combinations | `allDifferent`, `allowedCombinations`, `forbiddenCombinations`, `inverse`, `automaton` |
| Scheduling | `interval`, `optionalInterval`, `flexibleInterval`, `noOverlap`, `sequence`, `avoid`, `cumulative`, `reservoir` |
| Placement | `rectangle`, `optionalRectangle` (both can be `rotatable`), `noOverlap2D` |
| Routes | `arcsBetween`, `circuit`, `multipleCircuit` |
| Search | `timeLimit`, `numThreads`, `relativeGap`, `hint`, `decisionStrategy`, `parameters`, `onSolution`, `onLog` |
| Results | `solve`, `allSolutions`, `explainInfeasibility` |

## Installation

Add the dependency to your **Maven** or **Gradle** project.

### Maven

```xml

<dependency>
    <groupId>io.github.bartlomiejkrawczyk</groupId>
    <artifactId>optimization-kotlin-dsl</artifactId>
    <version>${version}</version>
</dependency>
```

### Gradle (Kotlin DSL)

```kotlin
dependencies {
    implementation("io.github.bartlomiejkrawczyk:optimization-kotlin-dsl:${version}")
}
```

## Build Configuration

This project is built with **Gradle** and configured for publication to **GitHub Packages**.
To build and test locally:

```bash
./gradlew clean build
```

To publish to GitHub Packages repository:

```bash
./gradlew publish
```

Make sure to set the following environment variables or Gradle properties:

```bash
GITHUB_ACTOR=your_github_username
GITHUB_TOKEN=your_personal_access_token
```

## License

This project is licensed under the [MIT License](https://opensource.org/licenses/MIT).

## Contributing

Contributions are welcome!

If you'd like to contribute:

1. Fork the repository
2. Create a new branch (`feature/my-feature` or `fix/my-bug`)
3. Commit your changes
4. Open a Pull Request

Issues, suggestions, and improvements are highly appreciated.

## Links

- [Google OR-Tools Documentation](https://developers.google.com/optimization)
- [Google OR-Tools Repository](https://github.com/google/or-tools)
- [Kotlin DSL Reference](https://kotlinlang.org/docs/type-safe-builders.html)
- [Project Repository](https://github.com/bartlomiejkrawczyk/optimization-kotlin-dsl)

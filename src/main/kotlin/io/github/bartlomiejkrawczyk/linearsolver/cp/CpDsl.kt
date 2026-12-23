package io.github.bartlomiejkrawczyk.linearsolver.cp

/**
 * Builds and solves a constraint programming model with Google's CP-SAT solver.
 *
 * Suited to scheduling, placement and assignment problems over integers.
 *
 * Example:
 * ```kotlin
 * val solution = cpSolve {
 *     val cut = interval("cut", start = 0..100, duration = 4)
 *     val weld = interval("weld", start = 0..100, duration = 3)
 *     noOverlap(cut, weld)
 *     min(maxOf(cut.end, weld.end))
 * }
 * println(solution["cut.start"])
 * ```
 *
 * @param block The DSL block describing variables, constraints and an optional objective.
 * @return A [CpSolution] with the status and values.
 */
public fun cpSolve(block: CpModelBuilder.() -> Unit): CpSolution {
    val builder = CpModelBuilder()
    builder.block()
    return builder.solve()
}

/**
 * Runs a constraint programming block and returns its own result.
 *
 * Call [CpModelBuilder.solve] inside the block, possibly several times.
 *
 * Example:
 * ```kotlin
 * val start = cpOptimize {
 *     val cut = interval("cut", start = 0..100, duration = 4)
 *     cut.start ge 7
 *     min(cut.end)
 *     solve()
 *     cut.startValue
 * }
 * ```
 */
public fun <T> cpOptimize(block: CpModelBuilder.() -> T): T = CpModelBuilder().block()

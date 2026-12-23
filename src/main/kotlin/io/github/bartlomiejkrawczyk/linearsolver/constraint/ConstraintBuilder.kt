package io.github.bartlomiejkrawczyk.linearsolver.constraint

import io.github.bartlomiejkrawczyk.linearsolver.OptimizerDslMarker
import io.github.bartlomiejkrawczyk.linearsolver.expression.Polynomial

/**
 * Builder for creating named linear constraints in the optimization model.
 *
 * Supports:
 * - Expression comparisons: `le`, `ge`, `eq`
 * - Boolean logic: `not`, `and`, `or`, `xor`, `allOf`, `noneOf`, `nOf`, `atLeast`, `atMost`
 *
 * Example:
 * ```kotlin
 * constraint {
 *     x1 + 2*x2 le 10
 * }
 *
 * "logic constraint - 1" {
 *     boolVar1 and boolVar2
 * }
 *
 * "logic constraint - 2" {
 *     boolVar3 or boolVar4
 * }
 *
 * "numeric constraint" {
 *     x1 + 2*x2 le 3*x1 - 10
 * }
 * ```
 *
 * @param name Optional constraint name.
 */
@OptimizerDslMarker
public open class ConstraintBuilder(
    private val name: String? = null,
) : ConstraintScope() {

    private val created = mutableListOf<Constraint>()

    /** Runs [block], rejecting it if it creates constraints other than its result, which would be lost. */
    internal fun single(block: ConstraintBuilder.() -> Constraint): Constraint {
        val result = block()
        val dropped = created.filter { it !== result }
        require(dropped.isEmpty()) {
            "A constraint block registers only its last constraint, so these would be lost: " +
                    dropped.joinToString("; ") + ". Use one block per constraint."
        }
        return result
    }

    override fun add(
        left: Polynomial,
        relationship: Relationship,
        right: Polynomial,
        upperBound: Double?,
    ): Constraint =
        Constraint(name = name, left = left, right = right, relationship = relationship, upperBound = upperBound)
            .also { created += it }
}

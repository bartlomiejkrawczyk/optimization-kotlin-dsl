package io.github.bartlomiejkrawczyk.linearsolver.constraint

import io.github.bartlomiejkrawczyk.linearsolver.OptimizerDslMarker
import io.github.bartlomiejkrawczyk.linearsolver.expression.BooleanVariable
import io.github.bartlomiejkrawczyk.linearsolver.expression.LinearExpression
import io.github.bartlomiejkrawczyk.linearsolver.expression.Polynomial
import io.github.bartlomiejkrawczyk.linearsolver.model.OptimizerExtensions

/**
 * The operators and boolean helpers that create constraints. Each creates exactly one.
 *
 * In a [SolverConfigurationBuilder][io.github.bartlomiejkrawczyk.linearsolver.model.SolverConfigurationBuilder] they
 * register the constraint immediately. In a [ConstraintBuilder] they only create it, and the block registers its result.
 */
@OptimizerDslMarker
public abstract class ConstraintScope internal constructor() : OptimizerExtensions {

    /** Creates a constraint, and registers it if this scope does so. */
    internal abstract fun add(
        left: Polynomial,
        relationship: Relationship,
        right: Polynomial,
        upperBound: Double? = null,
    ): Constraint

    /**
     * Requires the value to lie in [range], including both ends.
     *
     * Example:
     * ```kotlin
     * x + y within 1..5 // -> 1 <= x + y <= 5
     * ```
     */
    public infix fun Polynomial.within(range: IntRange): Constraint =
        within(range.first.toDouble()..range.last.toDouble())

    /**
     * Requires the value to lie in [range], including both ends.
     *
     * Example:
     * ```kotlin
     * x within 0.5..2.5 // -> 0.5 <= x <= 2.5
     * ```
     */
    public infix fun Polynomial.within(range: ClosedRange<Double>): Constraint {
        require(!range.isEmpty()) { "Range $range is empty" }
        return add(this, Relationship.WITHIN, LinearExpression(constant = range.start), range.endInclusive)
    }

    /**
     * Defines a "less than or equal to" constraint between two expressions.
     *
     * Examples:
     * ```kotlin
     * constraint { x1 + 2*x2 le 5 }
     * // -> x1 + 2*x2 <= 5
     *
     * constraint { totalCost le budget }
     * // -> totalCost <= budget
     * ```
     */
    public infix fun Polynomial.le(value: Number): Constraint {
        return add(this@le, Relationship.LESS_EQUALS, LinearExpression(constant = value.toDouble()))
    }

    /**
     * Defines a "less than or equal to" constraint between two expressions.
     *
     * Examples:
     * ```kotlin
     * constraint { x1 + 2*x2 le 5 }
     * // -> x1 + 2*x2 <= 5
     *
     * constraint { totalCost le budget }
     * // -> totalCost <= budget
     * ```
     */
    public infix fun Polynomial.le(other: Polynomial): Constraint {
        return add(this@le, Relationship.LESS_EQUALS, other)
    }

    /**
     * Defines a "less than or equal to" constraint between two expressions.
     *
     * Examples:
     * ```kotlin
     * constraint { x1 + 2*x2 le 5 }
     * // -> x1 + 2*x2 <= 5
     *
     * constraint { totalCost le budget }
     * // -> totalCost <= budget
     * ```
     */
    public infix fun Number.le(other: Polynomial): Constraint {
        return add(LinearExpression(constant = this@le.toDouble()), Relationship.LESS_EQUALS, other)
    }

    /**
     * Defines an equality constraint between two expressions.
     *
     * Examples:
     * ```kotlin
     * constraint { x1 + x2 eq 5 }
     * // -> x1 + x2 = 5
     *
     * constraint { demand eq supply }
     * // -> demand = supply
     * ```
     */
    public infix fun Polynomial.eq(value: Number): Constraint {
        return add(this@eq, Relationship.EQUALS, LinearExpression(constant = value.toDouble()))
    }

    /**
     * Defines an equality constraint between two expressions.
     *
     * Examples:
     * ```kotlin
     * constraint { x1 + x2 eq 5 }
     * // -> x1 + x2 = 5
     *
     * constraint { demand eq supply }
     * // -> demand = supply
     * ```
     */
    public infix fun Polynomial.eq(other: Polynomial): Constraint {
        return add(this@eq, Relationship.EQUALS, other)
    }

    /**
     * Defines an equality constraint between two expressions.
     *
     * Examples:
     * ```kotlin
     * constraint { x1 + x2 eq 5 }
     * // -> x1 + x2 = 5
     *
     * constraint { demand eq supply }
     * // -> demand = supply
     * ```
     */
    public infix fun Number.eq(other: Polynomial): Constraint {
        return add(LinearExpression(constant = this@eq.toDouble()), Relationship.EQUALS, other)
    }

    /**
     * Defines a "greater than or equal to" constraint between two expressions.
     *
     * Examples:
     * ```kotlin
     * constraint { x1 + 2*x2 ge 10 }
     * // -> x1 + 2*x2 >= 10
     *
     * constraint { revenue ge cost + 1000 }
     * // -> revenue >= cost + 1000
     * ```
     */
    public infix fun Polynomial.ge(value: Number): Constraint {
        return add(this@ge, Relationship.GREATER_EQUALS, LinearExpression(constant = value.toDouble()))
    }

    /**
     * Defines a "greater than or equal to" constraint between two expressions.
     *
     * Examples:
     * ```kotlin
     * constraint { x1 + 2*x2 ge 10 }
     * // -> x1 + 2*x2 >= 10
     *
     * constraint { revenue ge cost + 1000 }
     * // -> revenue >= cost + 1000
     * ```
     */
    public infix fun Polynomial.ge(other: Polynomial): Constraint {
        return add(this@ge, Relationship.GREATER_EQUALS, other)
    }

    /**
     * Defines a "greater than or equal to" constraint between two expressions.
     *
     * Examples:
     * ```kotlin
     * constraint { x1 + 2*x2 ge 10 }
     * // -> x1 + 2*x2 >= 10
     *
     * constraint { revenue ge cost + 1000 }
     * // -> revenue >= cost + 1000
     * ```
     */
    public infix fun Number.ge(other: Polynomial): Constraint {
        return add(LinearExpression(constant = this@ge.toDouble()), Relationship.GREATER_EQUALS, other)
    }

    /**
     * Defines a constraint `y = 1 - x` representing logical NOT.
     */
    public fun not(x: BooleanVariable, y: BooleanVariable): Constraint {
        return y eq 1 - x
    }

    /**
     * Defines a negated equality constraint.
     *
     * Example:
     * ```kotlin
     * constraint { x1 notEq x2 }
     * // -> x1 != x2
     * ```
     */
    public infix fun BooleanVariable.notEq(other: BooleanVariable): Constraint {
        return other eq 1 - this@notEq
    }

    /**
     * Defines AND constraints for two boolean variables.
     */
    public fun and(
        first: BooleanVariable,
        second: BooleanVariable,
    ): Constraint {
        return 2.0 eq first + second
    }

    /**
     * Defines AND constraints for two boolean variables.
     */
    @JvmName("infixAnd")
    public infix fun BooleanVariable.and(
        other: BooleanVariable,
    ): Constraint {
        return 2.0 eq this@and + other
    }

    /**
     * Defines AND constraints for multiple boolean variables.
     */
    public fun Array<BooleanVariable>.and(): Constraint {
        return this@and.sum() eq size
    }

    /**
     * Defines AND constraints for multiple boolean variables.
     */
    public fun Collection<BooleanVariable>.and(): Constraint {
        return this@and.sum() eq size
    }

    /**
     * Defines OR constraints for two boolean variables.
     */
    public fun or(
        first: BooleanVariable,
        second: BooleanVariable,
    ): Constraint {
        return 1.0 le first + second
    }

    /**
     * Defines OR constraints for two boolean variables.
     */
    @JvmName("infixOr")
    public infix fun BooleanVariable.or(
        other: BooleanVariable,
    ): Constraint {
        return 1.0 le this@or + other
    }

    /**
     * Defines OR constraints for multiple boolean variables.
     */
    public fun Array<BooleanVariable>.or(): Constraint {
        return this@or.sum() ge 1
    }

    /**
     * Defines OR constraints for multiple boolean variables.
     */
    public fun Collection<BooleanVariable>.or(): Constraint {
        return this@or.sum() ge 1
    }

    /** Defines XOR constraint for two boolean variables: `x1 + x2 = 1`. */
    public fun xor(
        first: BooleanVariable,
        second: BooleanVariable,
    ): Constraint {
        return first + second eq 1
    }

    /** Defines XOR constraint for two boolean variables: `x1 + x2 = 1`. */
    @JvmName("infixXor")
    public infix fun BooleanVariable.xor(
        other: BooleanVariable,
    ): Constraint {
        return this@xor + other eq 1
    }

    /** Constrains all variables to 1 (true). */
    @JvmName("allOfVararg")
    public fun allOf(vararg variables: BooleanVariable): Constraint {
        return variables.sum() eq variables.size
    }

    /** Constrains all variables to 1 (true). */
    public fun Array<BooleanVariable>.allOf(): Constraint {
        return this@allOf.sum() eq size
    }

    /** Constrains all variables to 1 (true). */
    public fun Collection<BooleanVariable>.allOf(): Constraint {
        return this@allOf.sum() eq size
    }

    /** Constrains all variables to 0 (false). */
    @JvmName("noneOfVararg")
    public fun noneOf(vararg variables: BooleanVariable): Constraint {
        return variables.sum() eq 0
    }

    /** Constrains all variables to 0 (false). */
    public fun Array<BooleanVariable>.noneOf(): Constraint {
        return this@noneOf.sum() eq 0
    }

    /** Constrains all variables to 0 (false). */
    public fun Iterable<BooleanVariable>.noneOf(): Constraint {
        return this@noneOf.sum() eq 0
    }

    /** Enforces exactly `n` variables to be 1. */
    @JvmName("nOfVararg")
    public fun nOf(n: Int, vararg variables: BooleanVariable): Constraint {
        return variables.sum() eq n
    }

    /** Enforces exactly `n` variables to be 1. */
    public fun Array<BooleanVariable>.nOf(n: Int): Constraint {
        return this@nOf.sum() eq n
    }

    /** Enforces exactly `n` variables to be 1. */
    public fun Iterable<BooleanVariable>.nOf(n: Int): Constraint {
        return this@nOf.sum() eq n
    }

    /** Enforces at least `n` variables to be 1. */
    @JvmName("atLeastVararg")
    public fun atLeast(n: Int, vararg variables: BooleanVariable): Constraint {
        return variables.sum() ge n
    }

    /** Enforces at least `n` variables to be 1. */
    public fun Array<BooleanVariable>.atLeast(n: Int): Constraint {
        return this@atLeast.sum() ge n
    }

    /** Enforces at least `n` variables to be 1. */
    public fun Iterable<BooleanVariable>.atLeast(n: Int): Constraint {
        return this@atLeast.sum() ge n
    }

    /** Enforces at most `n` variables to be 1. */
    @JvmName("atMostVararg")
    public fun atMost(n: Int, vararg variables: BooleanVariable): Constraint {
        return variables.sum() le n
    }

    /** Enforces at most `n` variables to be 1. */
    public fun Array<BooleanVariable>.atMost(n: Int): Constraint {
        return this@atMost.sum() le n
    }

    /** Enforces at most `n` variables to be 1. */
    public fun Iterable<BooleanVariable>.atMost(n: Int): Constraint {
        return this@atMost.sum() le n
    }
}

package io.github.bartlomiejkrawczyk.linearsolver.cp

import io.github.bartlomiejkrawczyk.linearsolver.expression.Expression
import io.github.bartlomiejkrawczyk.linearsolver.expression.VariableName

/** A decision variable of a constraint programming model. All values are integers. */
public sealed class CpVariable(
    public val name: VariableName,
    internal val range: LongRange,
) : Expression {

    override val coefficients: Map<VariableName, Double> = mapOf(name to 1.0)

    /** Value in the latest solution, or `null` when there is none. */
    internal var solution: Long? = null

    /**
     * Value of this variable in the latest solution.
     *
     * @throws IllegalStateException if the model has not been solved or has no solution.
     */
    public val solutionValue: Long
        get() = solution ?: throw IllegalStateException("Variable $name has no value: there is no solution")
}

/** An integer variable limited to a range or a set of values. */
public class CpIntVar internal constructor(
    name: VariableName,
    range: LongRange,
    /** The only allowed values, or `null` when the whole range is allowed. */
    internal val values: List<Long>? = null,
) : CpVariable(name, range) {
    override fun toString(): String = name.value
}

/** A boolean variable or its negation. In arithmetic it counts as 0 or 1. */
public sealed interface CpLiteral : Expression {

    /** Value in the latest solution. */
    public val booleanValue: Boolean

    /** Returns the negation, usable wherever a boolean is. */
    public operator fun not(): CpLiteral
}

/** A boolean variable. */
public class CpBoolVar internal constructor(name: VariableName) : CpVariable(name, 0L..1L), CpLiteral {

    override val booleanValue: Boolean
        get() = solutionValue == 1L

    override fun not(): CpLiteral = CpNegation(this)

    override fun toString(): String = name.value
}

internal class CpNegation(val variable: CpBoolVar) : CpLiteral {

    override val coefficients: Map<VariableName, Double> = mapOf(variable.name to -1.0)

    override val constant: Double = 1.0

    override val booleanValue: Boolean
        get() = !variable.booleanValue

    override fun not(): CpLiteral = variable

    override fun toString(): String = "!$variable"
}

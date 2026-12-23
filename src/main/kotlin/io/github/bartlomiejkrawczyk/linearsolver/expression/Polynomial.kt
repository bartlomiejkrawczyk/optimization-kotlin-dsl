package io.github.bartlomiejkrawczyk.linearsolver.expression

/**
 * Anything that can be used in constraints and objectives of the linear DSL.
 *
 * It is either a linear [Expression] or a [QuadraticExpression].
 */
public interface Polynomial {

    /** The mapping of variable names to their linear coefficients. */
    public val coefficients: Map<VariableName, Double>

    /** The constant term. */
    public val constant: Double

    /** The mapping of variable pairs to the coefficients of their products. Empty for linear expressions. */
    public val quadraticCoefficients: Map<VariablePair, Double>
}

/** Two variables that are multiplied. The order does not matter, and both can be the same. */
@ConsistentCopyVisibility
public data class VariablePair private constructor(
    val first: VariableName,
    val second: VariableName,
) {
    override fun toString(): String = if (first == second) "$first^2" else "$first*$second"

    public companion object {
        public operator fun invoke(a: VariableName, b: VariableName): VariablePair =
            if (a.value <= b.value) VariablePair(first = a, second = b) else VariablePair(first = b, second = a)
    }
}

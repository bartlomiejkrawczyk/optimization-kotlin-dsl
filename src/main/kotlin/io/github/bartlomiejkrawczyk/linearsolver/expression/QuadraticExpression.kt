package io.github.bartlomiejkrawczyk.linearsolver.expression

import io.github.bartlomiejkrawczyk.linearsolver.utils.OptimizerStringUtils.formatDouble

/**
 * An expression that can contain products of two variables, such as `x * x + 2 * x * y - 3`.
 *
 * It is not an [Expression], so using it where only linear expressions work does not compile.
 * Only [SCIP][io.github.bartlomiejkrawczyk.linearsolver.solver.SolverType.SCIP] solves quadratic models.
 */
public data class QuadraticExpression(
    override val quadraticCoefficients: Map<VariablePair, Double> = emptyMap(),
    override val coefficients: Map<VariableName, Double> = emptyMap(),
    override val constant: Double = 0.0,
) : Polynomial {

    public operator fun unaryMinus(): QuadraticExpression = this * -1

    public operator fun times(number: Number): QuadraticExpression = map { it * number.toDouble() }

    public operator fun div(number: Number): QuadraticExpression = map { it / number.toDouble() }

    public operator fun plus(number: Number): QuadraticExpression = copy(constant = constant + number.toDouble())

    public operator fun minus(number: Number): QuadraticExpression = copy(constant = constant - number.toDouble())

    public operator fun plus(other: Polynomial): QuadraticExpression = combine(this, other, sign = 1.0)

    public operator fun minus(other: Polynomial): QuadraticExpression = combine(this, other, sign = -1.0)

    private fun map(change: (Double) -> Double) = QuadraticExpression(
        quadraticCoefficients = quadraticCoefficients.mapValues { change(it.value) },
        coefficients = coefficients.mapValues { change(it.value) },
        constant = change(constant),
    )

    override fun toString(): String {
        val terms = (quadraticCoefficients.entries + coefficients.entries).map { (factor, coefficient) ->
            when (coefficient) {
                1.0 -> "$factor"
                -1.0 -> "-$factor"
                else -> "${formatDouble(coefficient)} $factor"
            }
        }
        val constantTerm = if (constant != 0.0 || terms.isEmpty()) listOf(formatDouble(constant)) else emptyList()
        return (terms + constantTerm).joinToString(" + ").replace("+ -", "- ")
    }
}

/** Adds [right], multiplied by [sign], to [left]. */
internal fun combine(left: Polynomial, right: Polynomial, sign: Double): QuadraticExpression = QuadraticExpression(
    quadraticCoefficients = merge(left.quadraticCoefficients, right.quadraticCoefficients, sign),
    coefficients = merge(left.coefficients, right.coefficients, sign),
    constant = left.constant + sign * right.constant,
)

/** Evaluates the expression, given the value of each variable. */
internal fun Polynomial.valueWith(valueOf: (VariableName) -> Double): Double =
    coefficients.entries.sumOf { (name, coefficient) -> coefficient * valueOf(name) } +
            quadraticCoefficients.entries.sumOf { (pair, coefficient) ->
                coefficient * valueOf(pair.first) * valueOf(pair.second)
            } + constant

private fun <K> merge(left: Map<K, Double>, right: Map<K, Double>, sign: Double): Map<K, Double> {
    val result = left.toMutableMap()
    for ((key, value) in right) result[key] = (result[key] ?: 0.0) + sign * value
    return result
}

/** Expands the product of two linear expressions. */
internal fun multiply(left: Expression, right: Expression): QuadraticExpression {
    val products = mutableMapOf<VariablePair, Double>()
    for ((a, x) in left.coefficients) {
        for ((b, y) in right.coefficients) {
            products.merge(VariablePair(a, b), x * y, Double::plus)
        }
    }
    return QuadraticExpression(
        quadraticCoefficients = products,
        coefficients = merge(
            left.coefficients.mapValues { it.value * right.constant },
            right.coefficients.mapValues { it.value * left.constant },
            sign = 1.0,
        ).filterValues { it != 0.0 },
        constant = left.constant * right.constant,
    )
}

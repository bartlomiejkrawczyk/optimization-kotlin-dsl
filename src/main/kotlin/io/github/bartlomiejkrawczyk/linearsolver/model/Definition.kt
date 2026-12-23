package io.github.bartlomiejkrawczyk.linearsolver.model

import io.github.bartlomiejkrawczyk.linearsolver.expression.Expression
import io.github.bartlomiejkrawczyk.linearsolver.expression.Variable

internal enum class ExactFunction { MAX, MIN, ABS }

/** Makes [result] exactly equal to [function] of [operands]. */
internal class Definition(
    val result: Variable,
    val function: ExactFunction,
    val operands: List<Expression>,
) {
    override fun toString(): String = "${result.name} = ${function.name.lowercase()}(${operands.joinToString()})"
}

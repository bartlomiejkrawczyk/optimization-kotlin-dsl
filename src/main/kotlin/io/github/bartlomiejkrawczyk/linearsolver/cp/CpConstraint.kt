package io.github.bartlomiejkrawczyk.linearsolver.cp

import com.google.ortools.sat.BoolVar
import com.google.ortools.sat.CpModel
import com.google.ortools.sat.IntVar
import com.google.ortools.sat.IntervalVar
import com.google.ortools.sat.LinearExpr
import com.google.ortools.sat.Literal
import io.github.bartlomiejkrawczyk.linearsolver.expression.Expression
import io.github.bartlomiejkrawczyk.linearsolver.expression.VariableName
import kotlin.math.abs
import com.google.ortools.sat.Constraint as NativeConstraint

/** Doubles represent every whole number exactly only up to this magnitude. */
private const val MAX_EXACT = 1L shl 53

internal fun isWhole(value: Double): Boolean = value % 1.0 == 0.0 && abs(value) <= MAX_EXACT

/** Checks a number before it is converted to a double, which would hide a loss of precision. */
internal fun requireExact(number: Number): Double {
    require(number !is Long || number in -MAX_EXACT..MAX_EXACT) { "Number $number is too large: the limit is 2^53" }
    return number.toDouble()
}

internal fun requireWhole(expression: Expression): Expression {
    for (value in expression.coefficients.values + expression.constant) {
        require(isWhole(value)) {
            "CP-SAT constraints need whole numbers of at most 2^53, but '$expression' contains $value. " +
                "Multiply both sides to remove fractions."
        }
    }
    return expression
}

/** Maps the Kotlin model to the native one while it is being built. */
internal class CpTranslation(val model: CpModel, val variables: Map<VariableName, IntVar>) {

    private val intervals = mutableMapOf<CpInterval, IntervalVar>()

    fun variable(name: VariableName): IntVar =
        variables[name] ?: throw IllegalStateException("Variable $name is used but was never declared")

    fun literal(literal: CpLiteral): Literal = when (literal) {
        is CpBoolVar -> booleanVariable(literal)
        is CpNegation -> booleanVariable(literal.variable).not()
    }

    private fun booleanVariable(variable: CpBoolVar): BoolVar =
        variable(variable.name) as? BoolVar
            ?: throw IllegalStateException("Variable ${variable.name} was declared as an integer, not a boolean")

    fun linear(expression: Expression): LinearExpr {
        val builder = LinearExpr.newBuilder().add(expression.constant.toLong())
        for ((name, coefficient) in expression.coefficients) {
            if (coefficient != 0.0) builder.addTerm(variable(name), coefficient.toLong())
        }
        return builder.build()
    }

    fun interval(interval: CpInterval): IntervalVar = intervals.getOrPut(interval) {
        val start = linear(interval.start)
        val duration = linear(interval.duration)
        val end = linear(interval.end)
        when (interval) {
            is CpOptionalInterval ->
                model.newOptionalIntervalVar(start, duration, end, literal(interval.present), interval.name)

            else -> model.newIntervalVar(start, duration, end, interval.name)
        }
    }
}

/** A constraint registered in a [CpModelBuilder]. */
public open class CpConstraint internal constructor(
    /** Name given by the surrounding `"name" { }` block, if any. */
    public val name: String?,
    private val description: String,
    private val translate: CpTranslation.() -> NativeConstraint,
) {
    internal open fun addTo(translation: CpTranslation): NativeConstraint {
        val constraint = translation.translate()
        name?.let { constraint.builder.name = it }
        return constraint
    }

    override fun toString(): String = if (name == null) description else "$name: $description"
}

/** A linear constraint, which can be limited to certain conditions with [onlyIf]. */
public class CpLinearConstraint internal constructor(
    name: String?,
    description: String,
    translate: CpTranslation.() -> NativeConstraint,
) : CpConstraint(name, description, translate) {

    private val conditions = mutableListOf<CpLiteral>()

    /**
     * Applies this constraint only when [condition] is true. Repeated calls add conditions.
     *
     * Example:
     * ```kotlin
     * weld.end le 12 onlyIf rush
     * ```
     */
    public infix fun onlyIf(condition: CpLiteral): CpLinearConstraint = apply { conditions += condition }

    /** Applies this constraint only when all [conditions] are true. */
    public fun onlyIf(vararg conditions: CpLiteral): CpLinearConstraint = apply { this.conditions += conditions }

    override fun addTo(translation: CpTranslation): NativeConstraint {
        val constraint = super.addTo(translation)
        if (conditions.isNotEmpty()) {
            constraint.onlyEnforceIf(conditions.map { translation.literal(it) }.toTypedArray())
        }
        return constraint
    }

    override fun toString(): String =
        if (conditions.isEmpty()) super.toString() else "${super.toString()} only if ${conditions.joinToString(" and ")}"
}

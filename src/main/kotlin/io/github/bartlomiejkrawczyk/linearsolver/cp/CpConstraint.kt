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

/** Converts a number used as plain data, such as a table entry. */
internal fun wholeNumber(number: Number): Long {
    if (number is Long) return number
    val value = number.toDouble()
    require(isWhole(value)) { "CP-SAT needs whole numbers of at most 2^53, but got $number" }
    return value.toLong()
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
        val present = interval.presence
        if (present == null) {
            model.newIntervalVar(start, duration, end, interval.name)
        } else {
            model.newOptionalIntervalVar(start, duration, end, literal(present), interval.name)
        }
    }
}

/** A constraint registered in a [CpModelBuilder]. */
public open class CpConstraint internal constructor(
    /** Name given by the surrounding `"name" { }` block, if any. */
    public val name: String?,
    internal val description: String,
    /** Marks constraints that only compute a helper variable and can never cause a conflict. */
    internal val isDefinition: Boolean = false,
    private val translate: CpTranslation.() -> NativeConstraint,
) {
    internal val conditions = mutableListOf<CpLiteral>()

    /** The expression this constraint limits and its range, or `null` for constraints that have no such form. */
    internal var limits: CpLimits? = null

    /**
     * Applies this constraint only when [condition] is true. Repeated calls add conditions.
     *
     * Example:
     * ```kotlin
     * weld.end le 12 onlyIf rush
     * noOverlap(cut, weld) onlyIf !secondMachine
     * ```
     */
    public open infix fun onlyIf(condition: CpLiteral): CpConstraint = apply { conditions += condition }

    /** Applies this constraint only when all [conditions] are true. */
    public fun onlyIf(vararg conditions: CpLiteral): CpConstraint = apply { conditions.forEach { onlyIf(it) } }

    internal fun addTo(translation: CpTranslation, guard: Literal? = null) {
        val constraint = translation.translate()
        name?.let { constraint.builder.name = it }
        val literals = conditions.map { translation.literal(it) } + listOfNotNull(guard)
        if (literals.isNotEmpty()) constraint.onlyEnforceIf(literals.toTypedArray())
    }

    internal fun copyConditionsTo(other: CpConstraint) {
        conditions.forEach { other.onlyIf(it) }
    }

    override fun toString(): String = buildString {
        name?.let { append("$it: ") }
        append(description)
        if (conditions.isNotEmpty()) append(" only if ${conditions.joinToString(" and ")}")
    }
}

/** Requires [expression] to lie in [range]. The smallest and largest `Long` stand for no limit. */
internal class CpLimits(val expression: Expression, val range: LongRange)

/** A linear constraint, which can also be tied to a boolean in both directions with [iff]. */
public class CpLinearConstraint internal constructor(
    name: String?,
    description: String,
    private val registerOpposite: () -> CpLinearConstraint,
    translate: CpTranslation.() -> NativeConstraint,
) : CpConstraint(name, description, translate = translate) {

    private var opposite: CpLinearConstraint? = null

    override fun onlyIf(condition: CpLiteral): CpLinearConstraint = apply {
        super.onlyIf(condition)
        opposite?.onlyIf(condition)
    }

    /**
     * Makes [literal] true exactly when this constraint holds.
     *
     * Example:
     * ```kotlin
     * val late = boolVar("late")
     * weld.end ge 13 iff late
     * min(cost + 50 * late)
     * ```
     */
    public infix fun iff(literal: CpLiteral): CpLinearConstraint {
        check(opposite == null) { "Constraint '$this' is already tied to a boolean" }
        val negated = registerOpposite()
        // Conditions given earlier limit both directions.
        copyConditionsTo(negated)
        onlyIf(literal)
        negated.onlyIf(!literal)
        opposite = negated
        return this
    }
}

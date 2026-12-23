package io.github.bartlomiejkrawczyk.linearsolver.cp

import io.github.bartlomiejkrawczyk.linearsolver.expression.Expression

/**
 * A span of time or space: it occupies `duration` units from [start] up to, but not including, [end].
 *
 * All three can be used in constraints and objectives.
 */
public open class CpInterval internal constructor(
    public val name: String,
    public val start: CpIntVar,
    public val duration: Expression,
    public val end: Expression,
) {
    /** Whether the interval takes place in the latest solution. Always true unless it is optional. */
    public open val isPresent: Boolean
        get() = true

    /** Start in the latest solution. Throws if the interval is absent. */
    public val startValue: Long
        get() = valueOf(start)

    /** Duration in the latest solution. Throws if the interval is absent. */
    public val durationValue: Long
        get() = valueOf(duration)

    /** End in the latest solution. Throws if the interval is absent. */
    public val endValue: Long
        get() = valueOf(end)

    private fun valueOf(expression: Expression): Long {
        val origin = start.solutionValue
        check(isPresent) { "Interval $name is absent in this solution" }
        return when (expression) {
            is CpVariable -> expression.solutionValue
            // A fixed duration is a constant, and its end is the start plus that constant.
            else -> expression.constant.toLong() + if (expression.coefficients.isEmpty()) 0 else origin
        }
    }

    override fun toString(): String = name
}

/**
 * An interval that may be left out.
 *
 * When absent, no-overlap and capacity rules ignore it. Linear constraints on its start or end
 * still apply, unless limited with `onlyIf item.present`.
 */
public class CpOptionalInterval internal constructor(
    name: String,
    start: CpIntVar,
    duration: Expression,
    end: Expression,
    public val present: CpLiteral,
) : CpInterval(name, start, duration, end) {

    override val isPresent: Boolean
        get() = present.booleanValue
}

/** An axis-aligned rectangle with a fixed size. */
public open class CpRectangle internal constructor(
    public val name: String,
    internal val horizontal: CpInterval,
    internal val vertical: CpInterval,
) {
    /** Lowest horizontal coordinate. */
    public val x: CpIntVar get() = horizontal.start

    /** Lowest vertical coordinate. */
    public val y: CpIntVar get() = vertical.start

    /** `x` plus the width. */
    public val xEnd: Expression get() = horizontal.end

    /** `y` plus the height. */
    public val yEnd: Expression get() = vertical.end

    /** Whether the rectangle is placed in the latest solution. Always true unless it is optional. */
    public val isPresent: Boolean get() = horizontal.isPresent

    /** [x] in the latest solution. Throws if the rectangle is absent. */
    public val xValue: Long get() = horizontal.startValue

    /** [y] in the latest solution. Throws if the rectangle is absent. */
    public val yValue: Long get() = vertical.startValue

    override fun toString(): String = name
}

/**
 * A rectangle that may be left out, for example when choosing which items to place.
 *
 * Linear constraints on its coordinates apply even when absent, unless limited with `onlyIf item.present`.
 */
public class CpOptionalRectangle internal constructor(
    name: String,
    horizontal: CpInterval,
    vertical: CpInterval,
    public val present: CpLiteral,
) : CpRectangle(name, horizontal, vertical)

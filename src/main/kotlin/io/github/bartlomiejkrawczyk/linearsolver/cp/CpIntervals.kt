package io.github.bartlomiejkrawczyk.linearsolver.cp

import io.github.bartlomiejkrawczyk.linearsolver.expression.Expression

/** The expressions of an interval, with the variables needed to read their values. */
internal class IntervalParts(
    val name: String,
    val start: CpIntVar,
    val duration: Expression,
    val end: Expression,
    private val variables: List<CpVariable>,
) {
    fun valueOf(expression: Expression): Long =
        expression.constant.toLong() + expression.coefficients.entries.sumOf { (name, coefficient) ->
            coefficient.toLong() * variables.first { it.name == name }.solutionValue
        }
}

/**
 * A span of time or space: it occupies `duration` units from [start] up to, but not including, [end].
 *
 * All three can be used in constraints and objectives.
 */
public open class CpInterval internal constructor(
    private val parts: IntervalParts,
    internal val presence: CpLiteral? = null,
) {
    public val name: String get() = parts.name
    public val start: CpIntVar get() = parts.start
    public val duration: Expression get() = parts.duration
    public val end: Expression get() = parts.end

    /** Whether the interval takes place in the latest solution. Always true unless it is optional. */
    public val isPresent: Boolean
        get() = presence?.booleanValue ?: true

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
        // Without a solution, this fails even for constants.
        start.solutionValue
        check(isPresent) { "Interval $name is absent in this solution" }
        return parts.valueOf(expression)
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
    parts: IntervalParts,
    public val present: CpLiteral,
) : CpInterval(parts, present)

/**
 * An interval that runs on exactly one of several options, such as machines or workers.
 *
 * Use the options in the rules of each machine, and the interval itself everywhere else.
 */
public class CpFlexibleInterval<T> internal constructor(
    parts: IntervalParts,
    presence: CpLiteral?,
    /** One optional interval per option. They share their start with this interval. */
    public val options: Map<T, CpOptionalInterval>,
) : CpInterval(parts, presence) {

    /** Returns the optional interval that is present when [option] is chosen. */
    public operator fun get(option: T): CpOptionalInterval =
        options[option] ?: throw IllegalArgumentException("Interval $name has no option $option, only ${options.keys}")

    /** The option chosen in the latest solution. Throws if the interval is absent. */
    public val selected: T
        get() {
            start.solutionValue
            check(isPresent) { "Interval $name is absent in this solution" }
            return options.entries.first { it.value.isPresent }.key
        }
}

/** Intervals that follow each other, created by [CpModelBuilder.sequence]. */
public class CpSequence internal constructor(
    public val intervals: List<CpInterval>,
    private val successors: Map<Pair<CpInterval, CpInterval>, CpBoolVar>,
    private val first: Map<CpInterval, CpBoolVar>,
) {
    /** True when [next] comes directly after [previous], for example to charge setup costs. */
    public fun follows(previous: CpInterval, next: CpInterval): CpLiteral =
        successors[previous to next]
            ?: throw IllegalArgumentException("$previous and $next are not two different intervals of this sequence")

    /** The present intervals in the order of the latest solution. */
    public val order: List<CpInterval>
        get() {
            val start = first.entries.firstOrNull { it.value.booleanValue }?.key
            return generateSequence(start) { current ->
                intervals.firstOrNull { it != current && successors.getValue(current to it).booleanValue }
            }.toList()
        }
}

/** An axis-aligned rectangle. */
public open class CpRectangle internal constructor(
    public val name: String,
    internal val horizontal: CpInterval,
    internal val vertical: CpInterval,
    /** Whether width and height are swapped, or `null` if the rectangle cannot rotate or is a square. */
    public val rotated: CpLiteral? = null,
) {
    /** Lowest horizontal coordinate. */
    public val x: CpIntVar get() = horizontal.start

    /** Lowest vertical coordinate. */
    public val y: CpIntVar get() = vertical.start

    /** Horizontal size, after a possible rotation. */
    public val width: Expression get() = horizontal.duration

    /** Vertical size, after a possible rotation. */
    public val height: Expression get() = vertical.duration

    /** `x` plus the width. */
    public val xEnd: Expression get() = horizontal.end

    /** `y` plus the height. */
    public val yEnd: Expression get() = vertical.end

    /** Whether the rectangle is placed in the latest solution. Always true unless it is optional. */
    public val isPresent: Boolean get() = horizontal.isPresent

    /** Whether the rectangle is rotated in the latest solution. */
    public val isRotated: Boolean get() = rotated?.booleanValue ?: false

    /** [x] in the latest solution. Throws if the rectangle is absent. */
    public val xValue: Long get() = horizontal.startValue

    /** [y] in the latest solution. Throws if the rectangle is absent. */
    public val yValue: Long get() = vertical.startValue

    /** [width] in the latest solution. Throws if the rectangle is absent. */
    public val widthValue: Long get() = horizontal.durationValue

    /** [height] in the latest solution. Throws if the rectangle is absent. */
    public val heightValue: Long get() = vertical.durationValue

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
    rotated: CpLiteral?,
    public val present: CpLiteral,
) : CpRectangle(name, horizontal, vertical, rotated)

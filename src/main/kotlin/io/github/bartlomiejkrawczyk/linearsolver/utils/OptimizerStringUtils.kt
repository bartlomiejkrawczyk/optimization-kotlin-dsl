package io.github.bartlomiejkrawczyk.linearsolver.utils

import kotlin.math.abs

public object OptimizerStringUtils {

    @JvmStatic
    public fun formatDouble(v: Double): String =
        if (v % 1.0 == 0.0 && abs(v) < Long.MAX_VALUE.toDouble())
            v.toLong().toString()
        else
            v.toString()
}

package io.github.bartlomiejkrawczyk.linearsolver.utils

import io.github.bartlomiejkrawczyk.linearsolver.utils.OptimizerStringUtils.formatDouble
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class OptimizerStringUtilsTest {

    @Test
    fun `whole numbers should be printed without a fraction`() {
        assertEquals("3", formatDouble(3.0))
        assertEquals("-3", formatDouble(-3.0))
        assertEquals("0", formatDouble(0.0))
    }

    @Test
    fun `fractions and infinities should be preserved`() {
        assertEquals("1.25", formatDouble(1.25))
        assertEquals("Infinity", formatDouble(Double.POSITIVE_INFINITY))
    }

    @Test
    fun `whole numbers beyond the Long range should keep their value`() {
        assertEquals(1e20, formatDouble(1e20).toDouble())
    }
}

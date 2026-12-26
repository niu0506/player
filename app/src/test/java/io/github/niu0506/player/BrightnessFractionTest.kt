package io.github.niu0506.player

import io.github.niu0506.player.ui.common.systemBrightnessToFraction
import org.junit.Assert.assertEquals
import org.junit.Test

class BrightnessFractionTest {

    @Test
    fun `zero and max map to ends`() {
        assertEquals(0f, systemBrightnessToFraction(0), 0.001f)
        assertEquals(1f, systemBrightnessToFraction(255), 0.001f)
    }

    @Test
    fun `unknown falls back to half`() {
        assertEquals(0.5f, systemBrightnessToFraction(null), 0.001f)
    }

    @Test
    fun `out of range is clamped`() {
        assertEquals(0f, systemBrightnessToFraction(-10), 0.001f)
        assertEquals(1f, systemBrightnessToFraction(999), 0.001f)
    }
}

package io.github.niu0506.player

import io.github.niu0506.player.domain.formatSpeedLabel
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedLabelFormatTest {

    @Test
    fun `integer speeds drop the decimal part`() {
        assertEquals("1x", formatSpeedLabel(1f))
        assertEquals("2x", formatSpeedLabel(2f))
        assertEquals("3x", formatSpeedLabel(3f))
    }

    @Test
    fun `fractional speeds keep their decimal text`() {
        assertEquals("0.5x", formatSpeedLabel(0.5f))
        assertEquals("1.25x", formatSpeedLabel(1.25f))
        assertEquals("1.5x", formatSpeedLabel(1.5f))
    }
}

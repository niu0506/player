package io.github.niu0506.player

import io.github.niu0506.player.domain.formatSpeedLabel
import io.github.niu0506.player.domain.nextSpeedOnTap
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

    @Test
    fun `tap toggles between normal and double speed`() {
        assertEquals(2f, nextSpeedOnTap(1f), 0.001f)
        assertEquals(1f, nextSpeedOnTap(2f), 0.001f)
    }

    @Test
    fun `other speeds jump to double speed`() {
        assertEquals(2f, nextSpeedOnTap(0.5f), 0.001f)
        assertEquals(2f, nextSpeedOnTap(1.5f), 0.001f)
        assertEquals(2f, nextSpeedOnTap(3f), 0.001f)
    }

    @Test
    fun `near double speed counts as double`() {
        assertEquals(1f, nextSpeedOnTap(2.0005f), 0.001f)
    }
}

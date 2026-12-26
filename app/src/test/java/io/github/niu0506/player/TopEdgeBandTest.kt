package io.github.niu0506.player

import io.github.niu0506.player.ui.common.topEdgeBandPx
import org.junit.Assert.assertEquals
import org.junit.Test

class TopEdgeBandTest {

    @Test
    fun `fallback wins when insets are zero`() {
        assertEquals(96, topEdgeBandPx(fallbackPx = 96, gestureInsetPx = 0, statusInsetPx = 0))
    }

    @Test
    fun `largest inset wins over fallback`() {
        assertEquals(120, topEdgeBandPx(fallbackPx = 96, gestureInsetPx = 120, statusInsetPx = 0))
        assertEquals(150, topEdgeBandPx(fallbackPx = 96, gestureInsetPx = 0, statusInsetPx = 150))
    }

    @Test
    fun `negative insets fall back to the fixed band`() {
        assertEquals(96, topEdgeBandPx(fallbackPx = 96, gestureInsetPx = -1, statusInsetPx = -1))
    }
}

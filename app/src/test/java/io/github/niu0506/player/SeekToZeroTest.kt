package io.github.niu0506.player

import androidx.media3.common.Player
import io.github.niu0506.player.playback.isExplicitSeekToZero
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeekToZeroTest {

    @Test
    fun `same item seek from positive to zero clears`() {
        assertTrue(
            isExplicitSeekToZero(Player.DISCONTINUITY_REASON_SEEK, true, 5_000, 0)
        )
    }

    @Test
    fun `seek from zero does not clear`() {
        assertFalse(
            isExplicitSeekToZero(Player.DISCONTINUITY_REASON_SEEK, true, 0, 0)
        )
    }

    @Test
    fun `cross item seek does not clear`() {
        assertFalse(
            isExplicitSeekToZero(Player.DISCONTINUITY_REASON_SEEK, false, 5_000, 0)
        )
    }

    @Test
    fun `non seek discontinuity does not clear`() {
        assertFalse(
            isExplicitSeekToZero(Player.DISCONTINUITY_REASON_INTERNAL, true, 5_000, 0)
        )
    }
}

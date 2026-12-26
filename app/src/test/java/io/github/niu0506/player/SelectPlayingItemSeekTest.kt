package io.github.niu0506.player

import io.github.niu0506.player.domain.shouldKeepLivePositionOnSelect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SelectPlayingItemSeekTest {

    @Test
    fun `tapping the item that is already playing keeps the live position`() {
        assertTrue(
            shouldKeepLivePositionOnSelect(
                isCurrentItem = true,
                ended = false,
                livePositionMs = 30 * 60_000L,
            )
        )
    }

    @Test
    fun `tapping a finished item still restarts from the beginning`() {
        assertFalse(
            shouldKeepLivePositionOnSelect(
                isCurrentItem = true,
                ended = true,
                livePositionMs = 180_000L,
            )
        )
    }

    @Test
    fun `tapping another item resumes that item`() {
        assertFalse(
            shouldKeepLivePositionOnSelect(
                isCurrentItem = false,
                ended = false,
                livePositionMs = 30 * 60_000L,
            )
        )
    }

    @Test
    fun `item sitting at the start is positioned by its record`() {
        assertFalse(
            shouldKeepLivePositionOnSelect(
                isCurrentItem = true,
                ended = false,
                livePositionMs = 0,
            )
        )
    }
}

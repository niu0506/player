package io.github.niu0506.player

import io.github.niu0506.player.domain.PlaybackProgressPolicy
import org.junit.Assert.assertEquals
import org.junit.Test

/** 统一进度策略的完成标记与展示口径。 */
class PlaybackProgressPolicyTest {

    @Test
    fun `completion marker uses list duration when either source says finished`() {
        assertEquals(
            65_000L,
            PlaybackProgressPolicy.completionMarkerDuration(
                positionMs = 59_000L,
                playerDurationMs = 60_000L,
                playlistDurationMs = 65_000L,
            ),
        )
        // 列表时长更短时，靠近列表末尾也按完成处理，标记写列表口径
        assertEquals(
            52_000L,
            PlaybackProgressPolicy.completionMarkerDuration(
                positionMs = 50_000L,
                playerDurationMs = 60_000L,
                playlistDurationMs = 52_000L,
            ),
        )
    }

    @Test
    fun `completion marker falls back to player duration when list duration is unknown`() {
        assertEquals(
            60_000L,
            PlaybackProgressPolicy.completionMarkerDuration(10_000L, 60_000L, 0L),
        )
    }

    @Test
    fun `display position keeps stored completion marker at player end`() {
        assertEquals(
            65_000L,
            PlaybackProgressPolicy.displayPosition(
                storedProgressMs = 65_000L,
                livePositionMs = 60_000L,
                playerDurationMs = 60_000L,
            ),
        )
        assertEquals(
            12_000L,
            PlaybackProgressPolicy.displayPosition(10_000L, 12_000L, 60_000L),
        )
    }
}

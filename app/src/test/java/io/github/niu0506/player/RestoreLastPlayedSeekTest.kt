package io.github.niu0506.player

import androidx.media3.common.Player
import io.github.niu0506.player.domain.PlaybackProgressPolicy
import io.github.niu0506.player.domain.ProgressWriteDecision
import io.github.niu0506.player.domain.resumablePositionMs
import io.github.niu0506.player.domain.shouldSeekOnRestore
import io.github.niu0506.player.playback.isExplicitSeekToZero
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RestoreLastPlayedSeekTest {

    @Test
    fun `resume point is restored when the current item still sits at the start`() {
        // 队列刚重建：播放器停在开头，按记忆续播
        assertTrue(
            shouldSeekOnRestore(hasResumePosition = true, isCurrentItem = true, livePositionMs = 0)
        )
    }

    @Test
    fun `background playback is never rewound to a stale record`() {
        // 后台已经播到 30 分钟，落盘记录还停在 10 分钟：不能 seek 回去
        assertFalse(
            shouldSeekOnRestore(
                hasResumePosition = true,
                isCurrentItem = true,
                livePositionMs = 30 * 60_000L,
            )
        )
    }

    @Test
    fun `finished current item keeps its position and memory`() {
        val duration = 180_000L
        assertFalse(
            shouldSeekOnRestore(
                hasResumePosition = false,
                isCurrentItem = true,
                livePositionMs = duration,
            )
        )
        assertFalse(
            shouldSeekOnRestore(hasResumePosition = false, isCurrentItem = true, livePositionMs = 0)
        )
    }

    @Test
    fun `another item is always selected`() {
        assertTrue(
            shouldSeekOnRestore(hasResumePosition = false, isCurrentItem = false, livePositionMs = 0)
        )
        assertTrue(
            shouldSeekOnRestore(hasResumePosition = true, isCurrentItem = false, livePositionMs = 0)
        )
        // 播放器停在别的条目上时，即使它位置很靠后也要切回上次播放的条目
        assertTrue(
            shouldSeekOnRestore(
                hasResumePosition = true,
                isCurrentItem = false,
                livePositionMs = 30 * 60_000L,
            )
        )
    }

    @Test
    fun `internal seek to zero would be mistaken for an explicit restart`() {
        val duration = 180_000L
        // 后台播完写入的是完成标记（总时长），随后不再有可续播位置
        assertEquals(
            ProgressWriteDecision.Store(duration),
            PlaybackProgressPolicy.writeDecision(duration, duration)
        )
        assertNull(resumablePositionMs(duration, duration))
        // 这时若还 seek 回 0，服务会按「用户显式回到开头」清掉这条播放记忆
        assertTrue(isExplicitSeekToZero(Player.DISCONTINUITY_REASON_SEEK, true, duration, 0))
        // 所以恢复上次播放时必须跳过这次 seek
        assertFalse(
            shouldSeekOnRestore(
                hasResumePosition = false,
                isCurrentItem = true,
                livePositionMs = duration,
            )
        )
    }
}

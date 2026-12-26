package io.github.niu0506.player

import androidx.media3.common.Player
import io.github.niu0506.player.domain.PlaybackProgressPolicy
import io.github.niu0506.player.domain.resumablePositionMs
import io.github.niu0506.player.playback.shouldCacheOldItemOnDiscontinuity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossItemProgressCacheTest {

    @Test
    fun `auto advance and user seek both cache the previous item`() {
        assertTrue(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_AUTO_TRANSITION))
        assertTrue(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_SEEK))
    }

    @Test
    fun `removal adjustment and internal changes do not write progress`() {
        assertFalse(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_REMOVE))
        assertFalse(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT))
        assertFalse(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_INTERNAL))
        assertFalse(shouldCacheOldItemOnDiscontinuity(Player.DISCONTINUITY_REASON_SILENCE_SKIP))
    }

    @Test
    fun `storing the next item duration would read as unfinished`() {
        val finished = 600_000L
        // 修复前：换项时把下一项（3 分钟）的时长当成上一项（10 分钟）的完成标记
        val nextItemDuration = 180_000L
        assertFalse(PlaybackProgressPolicy.isFinished(nextItemDuration, finished))
        assertEquals(nextItemDuration, resumablePositionMs(nextItemDuration, finished))

        // 上一项自己的时长才是完成标记：读侧认「已看完」且不再留续播点
        assertTrue(PlaybackProgressPolicy.isFinished(finished, finished))
        assertNull(resumablePositionMs(finished, finished))
    }
}

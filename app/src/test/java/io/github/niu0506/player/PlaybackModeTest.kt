package io.github.niu0506.player

import androidx.media3.common.Player
import io.github.niu0506.player.domain.PlaybackMode
import io.github.niu0506.player.domain.playbackModeConfig
import io.github.niu0506.player.domain.playbackModeOf
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackModeTest {

    @Test
    fun `order mode disables shuffle and repeat`() {
        val config = playbackModeConfig(PlaybackMode.ORDER)
        assertEquals(false, config.shuffleEnabled)
        assertEquals(Player.REPEAT_MODE_OFF, config.repeatMode)
    }

    @Test
    fun `repeat modes are exclusive with shuffle`() {
        assertEquals(false, playbackModeConfig(PlaybackMode.REPEAT_ALL).shuffleEnabled)
        assertEquals(Player.REPEAT_MODE_ALL, playbackModeConfig(PlaybackMode.REPEAT_ALL).repeatMode)
        assertEquals(false, playbackModeConfig(PlaybackMode.REPEAT_ONE).shuffleEnabled)
        assertEquals(Player.REPEAT_MODE_ONE, playbackModeConfig(PlaybackMode.REPEAT_ONE).repeatMode)
        assertEquals(true, playbackModeConfig(PlaybackMode.SHUFFLE).shuffleEnabled)
        assertEquals(Player.REPEAT_MODE_OFF, playbackModeConfig(PlaybackMode.SHUFFLE).repeatMode)
    }

    @Test
    fun `mode round trips through player state`() {
        PlaybackMode.entries.forEach { mode ->
            val config = playbackModeConfig(mode)
            assertEquals(mode, playbackModeOf(config.shuffleEnabled, config.repeatMode))
        }
    }

    @Test
    fun `shuffle wins over stale repeat state`() {
        // 旧版本允许随机与列表循环同时存在；合并入口后统一显示随机，下一次应用模式会纠正互斥值。
        assertEquals(PlaybackMode.SHUFFLE, playbackModeOf(true, Player.REPEAT_MODE_ALL))
        assertEquals(PlaybackMode.SHUFFLE, playbackModeOf(true, Player.REPEAT_MODE_ONE))
    }
}

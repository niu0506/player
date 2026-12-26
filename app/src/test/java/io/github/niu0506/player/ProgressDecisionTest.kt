package io.github.niu0506.player

import androidx.media3.common.Player
import io.github.niu0506.player.domain.PROGRESS_FINISH_TAIL_MS
import io.github.niu0506.player.domain.PlaybackProgressPolicy
import io.github.niu0506.player.domain.ProgressWriteDecision
import io.github.niu0506.player.domain.resumablePositionMs
import io.github.niu0506.player.playback.shouldRestoreResume
import io.github.niu0506.player.playback.shouldRestoreResumeOnTransition
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressDecisionTest {

    private val duration = 180_000L

    @Test
    fun `position well before end is stored`() {
        assertEquals(ProgressWriteDecision.Store(60_000L), PlaybackProgressPolicy.writeDecision(60_000, duration))
    }

    @Test
    fun `position inside tail is stored as completion`() {
        assertEquals(
            ProgressWriteDecision.Store(duration),
            PlaybackProgressPolicy.writeDecision(duration - 2_000, duration)
        )
    }

    @Test
    fun `exact end and beyond store completion at duration`() {
        assertEquals(ProgressWriteDecision.Store(duration), PlaybackProgressPolicy.writeDecision(duration, duration))
        assertEquals(
            ProgressWriteDecision.Store(duration),
            PlaybackProgressPolicy.writeDecision(duration + 1, duration)
        )
    }

    @Test
    fun `completion marker follows the list duration when the player duration is shorter`() {
        val playerDuration = 180_000L
        val playlistDuration = 190_000L
        // 播放器已到末尾，但列表（扫描）时长更大：标记要按列表时长写，
        // 读侧（列表进度与续播判定）才认得出「已看完」。
        assertEquals(
            ProgressWriteDecision.Store(playlistDuration),
            PlaybackProgressPolicy.writeDecision(playerDuration, playerDuration, playlistDuration)
        )
    }

    @Test
    fun `reaching the list duration also counts as completion`() {
        val playerDuration = 190_000L
        val playlistDuration = 180_000L
        assertEquals(
            ProgressWriteDecision.Store(playlistDuration),
            PlaybackProgressPolicy.writeDecision(playlistDuration - 1_000, playerDuration, playlistDuration)
        )
    }

    @Test
    fun `mid item position keeps the resume point`() {
        assertEquals(
            PlaybackProgressPolicy.writeDecision(60_000, 180_000, 190_000),
            ProgressWriteDecision.Store(60_000L)
        )
    }

    @Test
    fun `zero position is skipped rather than cleared`() {
        assertEquals(ProgressWriteDecision.Skip, PlaybackProgressPolicy.writeDecision(0, duration))
    }

    @Test
    fun `unknown duration keeps legacy semantics`() {
        assertEquals(ProgressWriteDecision.Skip, PlaybackProgressPolicy.writeDecision(0, 0))
        assertEquals(
            PlaybackProgressPolicy.writeDecision(5_000, 0),
            ProgressWriteDecision.Store(5_000L)
        )
        assertEquals(
            PlaybackProgressPolicy.writeDecision(5_000, -1),
            ProgressWriteDecision.Store(5_000L)
        )
    }

    @Test
    fun `tail is capped at ten percent of short media`() {

        assertFalse(PlaybackProgressPolicy.isFinished(8_900, 10_000))
        assertTrue(PlaybackProgressPolicy.isFinished(9_000, 10_000))
    }

    @Test
    fun `long media finishes inside the tail window`() {
        // 时长足够长时，决定边界的是 5 秒尾巴而不是 10%
        val duration = 10 * PROGRESS_FINISH_TAIL_MS

        assertFalse(PlaybackProgressPolicy.isFinished(duration - PROGRESS_FINISH_TAIL_MS - 1, duration))
        assertTrue(PlaybackProgressPolicy.isFinished(duration - PROGRESS_FINISH_TAIL_MS, duration))
    }

    @Test
    fun `resumable position ignores missing zero and finished entries`() {
        assertEquals(60_000L, resumablePositionMs(60_000, duration))
        assertNull(resumablePositionMs(null, duration))
        assertNull(resumablePositionMs(0, duration))
        assertNull(resumablePositionMs(duration, duration))
        assertNull(resumablePositionMs(duration - 1_000, duration))
    }

    @Test
    fun `unknown duration still allows resuming`() {
        assertEquals(60_000L, resumablePositionMs(60_000, 0))
    }

    @Test
    fun `auto transition restores even when callback is delayed`() {
        assertTrue(
            shouldRestoreResume(Player.MEDIA_ITEM_TRANSITION_REASON_AUTO, 60_000, 1_000)
        )
        assertFalse(
            shouldRestoreResume(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, 60_000, 1_000)
        )
        assertTrue(
            shouldRestoreResume(Player.MEDIA_ITEM_TRANSITION_REASON_SEEK, 500, 1_000)
        )
    }

    @Test
    fun `playlist change restores only when the playing item is replaced`() {
        // 删除正在播放的条目：新条目需要按记忆续播
        assertTrue(
            shouldRestoreResumeOnTransition(
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                "content://media/video/1",
                "content://media/video/2",
            )
        )
        // 启动建队：没有上一项，不能抢占当前项
        assertFalse(
            shouldRestoreResumeOnTransition(
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                null,
                "content://media/video/1",
            )
        )
        // 整体重建但当前项未变：保留当前位置
        assertFalse(
            shouldRestoreResumeOnTransition(
                Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED,
                "content://media/video/1",
                "content://media/video/1",
            )
        )
    }
}

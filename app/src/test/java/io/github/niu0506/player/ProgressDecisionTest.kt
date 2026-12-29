package io.github.niu0506.player

import androidx.media3.common.Player
import io.github.niu0506.player.data.MissingInfo
import io.github.niu0506.player.data.PlayerRepository
import io.github.niu0506.player.data.decidePruneCandidates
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

class PruneDecisionTest {

    private val videoPrefix = "content://media/external/video/media/"
    private val audioPrefix = "content://media/external/audio/media/"
    private val graceMs = PlayerRepository.MISSING_DELETE_GRACE_MS

    @Test
    fun `confirmed deletion removes the item immediately`() {
        val uri = "${videoPrefix}1"
        var confirmations = 0

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = null,
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = true,
            missingInfo = { null },
            confirmedDeleted = {
                confirmations++
                true
            },
            now = 1_000,
            graceMs = graceMs,
        )

        assertTrue(result.removedUris.contains(uri))
        assertTrue(result.missingUris.contains(uri))
        assertTrue(result.observedUris.contains(uri))
        assertEquals(1, confirmations)
    }

    @Test
    fun `unconfirmed first miss is kept and recorded`() {
        val uri = "${videoPrefix}1"

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = null,
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = false,
            missingInfo = { null },
            confirmedDeleted = { error("卷不可用时不应做单条确认") },
            now = 1_000,
            graceMs = graceMs,
        )

        assertTrue(result.removedUris.isEmpty())
        assertTrue(result.missingUris.contains(uri))
        assertTrue(result.observedUris.contains(uri))
    }

    @Test
    fun `grace expiry removes an item after repeated misses`() {
        val uri = "${videoPrefix}1"
        val now = 10 * graceMs
        val missing = mapOf(uri to MissingInfo(now - graceMs - 1, 1))

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = null,
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = false,
            missingInfo = { missing[it] },
            confirmedDeleted = { error("卷不可用时不应做单条确认") },
            now = now,
            graceMs = graceMs,
        )

        assertTrue(result.removedUris.contains(uri))
    }

    @Test
    fun `grace expiry is disabled while a removable volume is offline`() {
        val uri = "${videoPrefix}1"
        val now = 10 * graceMs
        val missing = mapOf(uri to MissingInfo(now - graceMs - 1, 3))

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = null,
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = false,
            missingInfo = { missing[it] },
            confirmedDeleted = { error("卷不可用时不应做单条确认") },
            now = now,
            graceMs = graceMs,
            allowGraceDelete = false,
        )

        assertTrue(result.missingUris.contains(uri))
        assertTrue(result.removedUris.isEmpty())
    }

    @Test
    fun `grace not expired still keeps the item`() {
        val uri = "${videoPrefix}1"
        val now = 10 * graceMs
        val missing = mapOf(uri to MissingInfo(now - graceMs + 1, 3))

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = null,
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = false,
            missingInfo = { missing[it] },
            confirmedDeleted = { false },
            now = now,
            graceMs = graceMs,
        )

        assertTrue(result.removedUris.isEmpty())
    }

    @Test
    fun `video is skipped when only partial visual permission is granted`() {
        val videoUri = "${videoPrefix}1"

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(videoUri)),
            videoKeys = null,
            audioKeys = emptySet(),
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = true,
            missingInfo = { null },
            confirmedDeleted = { error("部分授权时不应查询视频") },
            now = 1_000,
            graceMs = graceMs,
        )

        assertTrue(result.removedUris.isEmpty())
        assertTrue(result.missingUris.isEmpty())
        assertTrue(result.observedUris.isEmpty())
    }

    @Test
    fun `audio-only permission still checks audio entries`() {
        val videoUri = "${videoPrefix}1"
        val audioUri = "${audioPrefix}2"

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(videoUri), item(audioUri)),
            videoKeys = null,
            audioKeys = emptySet(),
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = false,
            missingInfo = { null },
            confirmedDeleted = { false },
            now = 1_000,
            graceMs = graceMs,
        )

        assertTrue(result.missingUris.contains(audioUri))
        assertFalse(result.missingUris.contains(videoUri))
        assertTrue(result.observedUris.contains(audioUri))
        assertFalse(result.observedUris.contains(videoUri))
    }

    @Test
    fun `unrelated uris are ignored`() {
        val uri = "file:///sdcard/movie.mp4"

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = emptySet(),
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = true,
            missingInfo = { null },
            confirmedDeleted = { error("非 MediaStore 条目不应查询") },
            now = 1_000,
            graceMs = graceMs,
        )

        assertTrue(result.missingUris.isEmpty())
        assertTrue(result.observedUris.isEmpty())
        assertTrue(result.removedUris.isEmpty())
    }

    @Test
    fun `external primary uri is matched against external volume keys`() {
        val uri = "content://media/external_primary/video/media/1"

        val result = decidePruneCandidates(
            playlistSnapshot = listOf(item(uri)),
            videoKeys = emptySet(),
            audioKeys = null,
            videoPrefix = videoPrefix,
            audioPrefix = audioPrefix,
            canConfirmImmediately = true,
            missingInfo = { null },
            confirmedDeleted = { true },
            now = 1_000,
            graceMs = graceMs,
        )

        assertTrue(result.missingUris.contains(uri))
        assertTrue(result.removedUris.contains(uri))
    }
}

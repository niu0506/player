package io.github.niu0506.player

import io.github.niu0506.player.data.MissingInfo
import io.github.niu0506.player.data.PlayerRepository
import io.github.niu0506.player.data.decidePruneCandidates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

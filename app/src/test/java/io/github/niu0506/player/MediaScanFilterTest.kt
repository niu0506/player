package io.github.niu0506.player

import io.github.niu0506.player.data.isExcludedAudioRow
import io.github.niu0506.player.data.isExcludedAudioType
import io.github.niu0506.player.data.scanDisplayNameOrFallback
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaScanFilterTest {

    @Test
    fun `null display name uses fallback`() {
        assertEquals("未知文件", scanDisplayNameOrFallback(null, "未知文件"))
    }

    @Test
    fun `blank display name uses fallback`() {
        assertEquals("未知文件", scanDisplayNameOrFallback("  \t ", "未知文件"))
    }

    @Test
    fun `normal display name is kept`() {
        assertEquals("第 1 集.mp4", scanDisplayNameOrFallback("第 1 集.mp4", "未知文件"))
    }

    @Test
    fun `ringtone notification and alarm are excluded`() {
        assertTrue(isExcludedAudioType(1, 0, 0))
        assertTrue(isExcludedAudioType(0, 1, 0))
        assertTrue(isExcludedAudioType(0, 0, 1))
        assertFalse(isExcludedAudioType(0, 0, 0))
    }

    @Test
    fun `music rows are kept`() {
        assertFalse(isExcludedAudioRow(0, 0, 0, isMusic = 1, isRecording = 0))
    }

    @Test
    fun `non music rows are excluded`() {
        assertTrue(isExcludedAudioRow(0, 0, 0, isMusic = 0, isRecording = 0))
    }

    @Test
    fun `recording rows are excluded`() {
        assertTrue(isExcludedAudioRow(0, 0, 0, isMusic = 1, isRecording = 1))
    }

    @Test
    fun `ringtone rows are excluded even when marked as music`() {
        assertTrue(isExcludedAudioRow(1, 0, 0, isMusic = 1, isRecording = 0))
    }
}

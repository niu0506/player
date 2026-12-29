package io.github.niu0506.player

import android.content.Intent
import io.github.niu0506.player.data.ExternalMediaStore
import io.github.niu0506.player.data.MissingInfo
import io.github.niu0506.player.data.canUseOriginalMediaUri
import io.github.niu0506.player.data.canonicalizeMissingMap
import io.github.niu0506.player.data.canonicalizeProgressMap
import io.github.niu0506.player.data.isExcludedAudioRow
import io.github.niu0506.player.data.isExcludedAudioType
import io.github.niu0506.player.data.mergeScannedMetadata
import io.github.niu0506.player.data.scanDisplayNameOrFallback
import io.github.niu0506.player.domain.isMediaStoreMediaUri
import io.github.niu0506.player.model.mediaKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalMediaStoreTest {

    @Test
    fun `only persistable intent grants can be persisted`() {
        assertFalse(ExternalMediaStore.canPersist(0))
        assertFalse(ExternalMediaStore.canPersist(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        assertTrue(
            ExternalMediaStore.canPersist(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        )
    }

    @Test
    fun `media store uris are used directly only with matching partition permission`() {
        assertTrue(
            canUseOriginalMediaUri(
                "content://media/external/video/media/1",
                hasVideoAccess = true,
                hasAudioAccess = false,
            )
        )
        assertFalse(
            canUseOriginalMediaUri(
                "content://media/external/video/media/1",
                hasVideoAccess = false,
                hasAudioAccess = true,
            )
        )
        assertTrue(
            canUseOriginalMediaUri(
                "content://media/external_primary/audio/media/2",
                hasVideoAccess = false,
                hasAudioAccess = true,
            )
        )
        assertFalse(
            canUseOriginalMediaUri(
                "content://com.android.providers.downloads.documents/document/1",
                hasVideoAccess = true,
                hasAudioAccess = true,
            )
        )
    }
}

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

class MediaStoreUriTest {

    @Test
    fun `media library uris are deletable`() {
        assertTrue(isMediaStoreMediaUri("content://media/external/video/media/42"))
        assertTrue(isMediaStoreMediaUri("content://media/external/audio/media/7?x=1"))
    }

    @Test
    fun `external provider uris are not deletable`() {
        assertFalse(isMediaStoreMediaUri("content://com.android.providers.downloads.documents/document/1"))
        assertFalse(isMediaStoreMediaUri("content://com.example.fileprovider/sdcard/movie.mp4"))
        assertFalse(isMediaStoreMediaUri("file:///sdcard/movie.mp4"))
    }
}

/** 媒体身份键与旧库兼容归并。 */
class MediaKeyTest {

    @Test
    fun `provider resource query identity is preserved while transient parameters are ignored`() {
        assertNotEquals(
            mediaKey("content://example.provider/video?id=100"),
            mediaKey("content://example.provider/video?id=200"),
        )
        assertEquals(
            mediaKey("content://example.provider/video?id=100&token=old"),
            mediaKey("content://example.provider/video?token=new&id=100"),
        )
    }

    @Test
    fun `query and trailing slash collapse to the same media key`() {
        assertEquals(
            mediaKey("content://media/video/1"),
            mediaKey("content://media/video/1/?token=abc"),
        )
        assertEquals("content://media/video/1", mediaKey("content://media/video/1?x=1").value)
    }

    @Test
    fun `external primary volume aliases the external volume`() {
        assertEquals(
            mediaKey("content://media/external/video/media/42"),
            mediaKey("content://media/external_primary/video/media/42?token=old"),
        )
    }

    @Test
    fun `duplicate progress aliases keep the furthest position`() {
        val canonical = canonicalizeProgressMap(
            mapOf(
                "content://media/video/1" to 10_000L,
                "content://media/video/1?token=old" to 45_000L,
            )
        )

        assertEquals(mapOf("content://media/video/1" to 45_000L), canonical)
    }

    @Test
    fun `duplicate missing aliases keep earliest time and largest miss count`() {
        val canonical = canonicalizeMissingMap(
            mapOf(
                "content://media/video/1" to MissingInfo(firstMissingMs = 200, missCount = 1),
                "content://media/video/1?token=old" to MissingInfo(firstMissingMs = 100, missCount = 3),
            )
        )

        assertEquals(
            mapOf("content://media/video/1" to MissingInfo(firstMissingMs = 100, missCount = 3)),
            canonical,
        )
    }
}

class ScannedMetadataMergeTest {

    @Test
    fun `existing item metadata is refreshed from scan`() {
        val items = listOf(item("content://video/1", "旧名.mp4", 10_000, "旧目录"))
        val scanned = listOf(item("content://video/1", "新名.mp4", 20_000, "新目录"))

        val result = mergeScannedMetadata(items, scanned)

        assertEquals("新名.mp4", result.single().name)
        assertEquals(20_000L, result.single().duration)
        assertEquals("新目录", result.single().folderKey)
    }

    @Test
    fun `blank name and zero duration keep existing values`() {
        val items = listOf(item("content://video/1", "旧名.mp4", 10_000, "目录"))
        val scanned = listOf(item("content://video/1", "  ", 0, "目录"))

        val result = mergeScannedMetadata(items, scanned)

        assertEquals("旧名.mp4", result.single().name)
        assertEquals(10_000L, result.single().duration)
    }

    @Test
    fun `moving to root clears the folder key`() {
        val items = listOf(item("content://video/1", "剧.mp4", 10_000, "Movies/剧A"))
        val scanned = listOf(item("content://video/1", "剧.mp4", 10_000, ""))

        assertEquals("", mergeScannedMetadata(items, scanned).single().folderKey)
    }

    @Test
    fun `items not present in scan keep their metadata`() {
        val items = listOf(item("content://video/9", "第9集.mp4", 10_000, "Movies/剧A"))
        val scanned = listOf(item("content://video/1", "第1集.mp4", 10_000, "Movies/剧A"))

        val result = mergeScannedMetadata(items, scanned)

        assertEquals(items, result)
        assertTrue(result === items)
    }

    @Test
    fun `empty scan returns the original list`() {
        val items = listOf(item("content://video/1", "第1集.mp4"))
        assertTrue(mergeScannedMetadata(items, emptyList()) === items)
    }

    @Test
    fun `uri set and size are preserved`() {
        val items = listOf(
            item("content://video/1", "第1集.mp4"),
            item("content://video/2", "第2集.mp4"),
        )
        val scanned = listOf(item("content://video/1", "第1集（重命名）.mp4", 10_000, "Movies"))
        val result = mergeScannedMetadata(items, scanned)

        assertEquals(items.size, result.size)
        assertEquals(
            items.map { it.uri.toString() }.toSet(),
            result.map { it.uri.toString() }.toSet(),
        )
    }
}

package io.github.niu0506.player

import io.github.niu0506.player.data.MIN_SCAN_DURATION_MS
import io.github.niu0506.player.data.reconcilePlaylist
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ScanReconcileTest {

    @Test
    fun `manual scan appends new items that are long enough`() {
        val current = listOf(item("content://video/1", "第1集.mp4", 10_000, "剧A"))
        val scanned = listOf(
            item("content://video/1", "第1集.mp4", 10_000, "剧A"),
            item("content://video/2", "第2集.mp4", 10_000, "剧A"),
        )

        val result = reconcilePlaylist(current, scanned, null, emptySet())

        assertEquals(1, result.addedCount)
        assertEquals(0, result.removedCount)
        assertEquals(2, result.playlist.size)
        assertTrue(result.playlist.any { it.name == "第2集.mp4" })
    }

    @Test
    fun `short clips are not imported`() {
        val scanned = listOf(item("content://video/short", "提示音.mp4", MIN_SCAN_DURATION_MS - 1))

        val result = reconcilePlaylist(emptyList(), scanned, null, emptySet())

        assertEquals(0, result.addedCount)
        assertTrue(result.playlist.isEmpty())
    }

    @Test
    fun `clip exactly at the minimum duration is imported`() {
        val scanned = listOf(item("content://video/exact", "刚好.mp4", MIN_SCAN_DURATION_MS))

        val result = reconcilePlaylist(emptyList(), scanned, null, emptySet())

        assertEquals(1, result.addedCount)
        assertEquals(1, result.playlist.size)
    }

    @Test
    fun `scan appends new files without manual trigger`() {
        val current = listOf(item("content://video/1", "第1集.mp4", 10_000))
        val scanned = listOf(
            item("content://video/1", "第1集.mp4", 10_000),
            item("content://video/2", "第2集.mp4", 10_000),
        )

        val result = reconcilePlaylist(current, scanned, null, emptySet())

        assertEquals(1, result.addedCount)
        assertEquals(2, result.playlist.size)
        assertTrue(result.playlist.any { it.uri.toString() == "content://video/2" })
    }

    @Test
    fun `removed uris are pruned and counted`() {
        val current = listOf(
            item("content://video/1", "第1集.mp4", 10_000),
            item("content://video/2", "第2集.mp4", 10_000),
        )
        val scanned = listOf(item("content://video/2", "第2集.mp4", 10_000))

        val result = reconcilePlaylist(
            current,
            scanned,
            null,
            removedUris = setOf("content://video/1"),
        )

        assertEquals(1, result.removedCount)
        assertEquals(listOf("content://video/2"), result.playlist.map { it.uri.toString() })
    }

    @Test
    fun `duplicate scan entries are added once`() {
        val scanned = listOf(
            item("content://video/1", "第1集.mp4", 10_000),
            item("content://video/1", "第1集.mp4", 10_000),
        )

        val result = reconcilePlaylist(emptyList(), scanned, null, emptySet())

        assertEquals(1, result.addedCount)
        assertEquals(1, result.playlist.size)
    }

    @Test
    fun `existing metadata is refreshed without adding or removing items`() {
        val current = listOf(item("content://video/1", "旧名.mp4", 10_000, "剧A"))
        val scanned = listOf(item("content://video/1", "新名.mp4", 20_000, "剧A"))

        val result = reconcilePlaylist(current, scanned, null, emptySet())

        assertEquals(listOf("新名.mp4"), result.playlist.map { it.name })
        assertEquals(20_000L, result.playlist.single().duration)
        assertEquals(0, result.addedCount)
        assertEquals(0, result.removedCount)
    }

    @Test
    fun `folder changes reorder grouped items before ungrouped ones`() {
        val current = listOf(
            item("content://video/1", "Z.mp4", 10_000, ""),
            item("content://video/2", "A.mp4", 10_000, ""),
        )
        val scanned = listOf(
            item("content://video/1", "Z.mp4", 10_000, "Movies"),
            item("content://video/2", "A.mp4", 10_000, "Movies"),
        )

        val result = reconcilePlaylist(current, scanned, null, emptySet())

        assertEquals(listOf("A.mp4", "Z.mp4"), result.playlist.map { it.name })
    }

    @Test
    fun `items missing from scan keep their old metadata`() {
        val current = listOf(item("content://video/9", "离线.mp4", 10_000, "剧A"))
        val scanned = listOf(item("content://video/1", "在线.mp4", 10_000, "剧A"))

        val result = reconcilePlaylist(current, scanned, null, emptySet())

        val offline = result.playlist.first { it.uri.toString() == "content://video/9" }
        assertEquals("离线.mp4", offline.name)
        assertEquals("剧A", offline.folderKey)
        // 新扫描到的文件照常导入，不再因为静默扫描而丢弃
        assertEquals(1, result.addedCount)
        assertEquals(2, result.playlist.size)
    }
}

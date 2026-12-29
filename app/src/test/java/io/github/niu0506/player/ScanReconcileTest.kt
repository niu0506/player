package io.github.niu0506.player

import io.github.niu0506.player.data.MIN_SCAN_DURATION_MS
import io.github.niu0506.player.data.MissingInfo
import io.github.niu0506.player.data.encodeMissingJson
import io.github.niu0506.player.data.mergeMissingRecords
import io.github.niu0506.player.data.parseMissingJson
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

class MissingRecordsTest {

    @Test
    fun `null or empty json returns empty map`() {
        assertEquals(emptyMap<String, MissingInfo>(), parseMissingJson(null))
        assertEquals(emptyMap<String, MissingInfo>(), parseMissingJson(""))
    }

    @Test
    fun `garbage json returns empty map`() {
        assertEquals(emptyMap<String, MissingInfo>(), parseMissingJson("{not valid json"))
    }

    @Test
    fun `encode then parse round trips`() {
        val state = mapOf(
            "content://video/1" to MissingInfo(1_700_000_000_000L, 3),
            "content://audio/2" to MissingInfo(1_700_000_001_000L, 0)
        )
        assertEquals(state, parseMissingJson(encodeMissingJson(state)))
    }

    @Test
    fun `empty map round trips to empty string map`() {
        assertEquals(emptyMap<String, MissingInfo>(), parseMissingJson(encodeMissingJson(emptyMap())))
    }

    @Test
    fun `entries with non positive first missing time are dropped`() {
        val json = """{"a":{"first":0,"count":5},"b":{"first":-1,"count":2},"c":{"first":123,"count":1}}"""
        assertEquals(mapOf("c" to MissingInfo(123L, 1)), parseMissingJson(json))
    }

    @Test
    fun `entry with missing time but no count defaults count to zero`() {
        assertEquals(mapOf("a" to MissingInfo(100L, 0)), parseMissingJson("""{"a":{"first":100}}"""))
    }

    @Test
    fun `non object values are skipped`() {
        val json = """{"a":123,"b":"x"}"""
        assertEquals(emptyMap<String, MissingInfo>(), parseMissingJson(json))
    }
}

class MissingRecordsMergeTest {

    private val now = 1_700_000_000_000L

    @Test
    fun `first miss starts at count one`() {
        val result = mergeMissingRecords(emptyMap(), listOf("a"), emptyList(), emptySet(), now)
        assertEquals(mapOf("a" to MissingInfo(now, 1)), result)
    }

    @Test
    fun `repeated miss keeps first time and increments count`() {
        val current = mapOf("a" to MissingInfo(now - 1_000, 2))
        val result = mergeMissingRecords(current, listOf("a"), emptyList(), emptySet(), now)
        assertEquals(mapOf("a" to MissingInfo(now - 1_000, 3)), result)
    }

    @Test
    fun `observed uri is removed`() {
        val current = mapOf(
            "a" to MissingInfo(now - 1_000, 1),
            "b" to MissingInfo(now - 1_000, 1)
        )
        val result = mergeMissingRecords(current, emptyList(), listOf("a"), emptySet(), now)
        assertEquals(mapOf("b" to MissingInfo(now - 1_000, 1)), result)
    }

    @Test
    fun `removed uri wins over missing and observed`() {
        val current = mapOf("a" to MissingInfo(now - 1_000, 1))
        val result = mergeMissingRecords(current, listOf("a"), listOf("a"), setOf("a"), now)
        assertEquals(emptyMap<String, MissingInfo>(), result)
    }

    @Test
    fun `same uri observed and missing stays missing and increments`() {
        val current = mapOf("a" to MissingInfo(now - 1_000, 1))
        val result = mergeMissingRecords(current, listOf("a"), listOf("a"), emptySet(), now)
        assertEquals(mapOf("a" to MissingInfo(now - 1_000, 2)), result)
    }
}

package io.github.niu0506.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 通过生产排序入口验证名称自然序；同名时以同一 URI 判定相等。 */
internal fun naturalOrder(a: String, b: String): Int {
    fun rule(name: String) = item("test://$name", name)
    return comparePlaylistItems(rule(a), rule(b))
}

/** 通过生产排序入口验证文件夹路径自然序；同路径时判定相等。 */
internal fun folderOrder(a: String, b: String): Int {
    fun rule(folder: String) = item("test://same", "same", 0L, folder)
    return comparePlaylistItems(rule(a), rule(b))
}

class NaturalOrderTest {

    private val comparator = Comparator<String> { a, b -> naturalOrder(a, b) }

    private fun sign(x: Int): Int = if (x > 0) 1 else if (x < 0) -1 else 0

    @Test
    fun `episode numbers compare by value not by text`() {
        assertTrue(naturalOrder("第2集", "第10集") < 0)
        assertTrue(naturalOrder("第10集", "第100集") < 0)
        assertTrue(naturalOrder("E02", "E10") < 0)
    }

    @Test
    fun `episodes are ordered naturally`() {
        val names = listOf("第10集", "第2集", "第11集", "第1集", "第9集")
        assertEquals(
            listOf("第1集", "第2集", "第9集", "第10集", "第11集"),
            names.sortedWith(comparator)
        )
    }

    @Test
    fun `leading zeros are resolved deterministically`() {
        assertTrue(naturalOrder("1", "01") < 0)
        assertEquals(
            sign(naturalOrder("01", "1")),
            -sign(naturalOrder("1", "01"))
        )
    }

    @Test
    fun `shorter name with the same prefix comes first`() {
        assertTrue(naturalOrder("第2集", "第2集B") < 0)
        assertTrue(naturalOrder("第2集", "第2集 完") < 0)
        assertEquals(
            sign(naturalOrder("第2集B", "第2集 完")),
            -sign(naturalOrder("第2集 完", "第2集B"))
        )
    }

    @Test
    fun `case differences are broken deterministically`() {
        assertTrue(naturalOrder("e02", "E02") != 0)
        assertEquals(sign(naturalOrder("e02", "E02")), -sign(naturalOrder("E02", "e02")))
        assertTrue(naturalOrder("ep01", "EP01") != 0)
    }

    @Test
    fun `mixed languages stay deterministic`() {
        assertEquals(
            sign(naturalOrder("第1集", "EP01")),
            -sign(naturalOrder("EP01", "第1集"))
        )
    }

    @Test
    fun `names without digits do not crash and stay deterministic`() {
        assertTrue(naturalOrder("番外.mp4", "第1集.mp4") != 0)
        assertEquals(
            sign(naturalOrder("番外.mp4", "第1集.mp4")),
            -sign(naturalOrder("第1集.mp4", "番外.mp4"))
        )
    }

    @Test
    fun `very long digit runs compare without overflow`() {
        val huge = "第999999999999999999999集"
        assertTrue(naturalOrder("第2集", huge) < 0)
        assertTrue(naturalOrder(huge, "第2集") > 0)
    }

    @Test
    fun `natural compare is a total order`() {
        val names = listOf(
            "第1集", "第2集", "第10集", "第11集", "第2集 完",
            "E02", "E10", "ep01", "番外.mp4", "01", "1"
        )
        for (a in names) {
            assertEquals(0, naturalOrder(a, a))
            for (b in names) {
                assertEquals(sign(naturalOrder(a, b)), -sign(naturalOrder(b, a)))
            }
        }
        val sorted = names.sortedWith(comparator)
        assertEquals(sorted, names.reversed().sortedWith(comparator))
        assertEquals(sorted, sorted.sortedWith(comparator))
    }
}

class FolderPathOrderTest {

    private fun sign(x: Int): Int = if (x > 0) 1 else if (x < 0) -1 else 0

    private val paths = listOf(
        "Movies/剧A",
        "Movies/剧A/第1季",
        "Movies/剧A/第2季",
        "Movies/剧A/第10季",
        "Movies/剧A/第11季",
        "Movies/剧A/第20季",
        "Movies/剧A/Season 2",
        "Movies/剧A/Season 10",
        "Movies/剧A2/第1季",
        "Movies/剧B/第1季",
        "剧C/第1季",
    )

    @Test
    fun `season folder numbers compare by value`() {
        assertTrue(folderOrder("Movies/剧A/第2季", "Movies/剧A/第10季") < 0)
        assertTrue(folderOrder("Movies/剧A/第10季", "Movies/剧A/第2季") > 0)
        assertTrue(folderOrder("Movies/剧A/Season 2", "Movies/剧A/Season 10") < 0)
        assertTrue(folderOrder("Movies/剧A/第1季", "Movies/剧A/第11季") < 0)
    }

    @Test
    fun `season folders sort ascending regardless of input order`() {
        val shuffled = listOf(
            "Movies/剧A/第10季",
            "Movies/剧A/第1季",
            "Movies/剧A/第20季",
            "Movies/剧A/第2季",
            "Movies/剧A/第11季",
        )
        val expected = listOf(
            "Movies/剧A/第1季",
            "Movies/剧A/第2季",
            "Movies/剧A/第10季",
            "Movies/剧A/第11季",
            "Movies/剧A/第20季",
        )
        val comparator = Comparator<String> { a, b -> folderOrder(a, b) }
        assertEquals(expected, shuffled.sortedWith(comparator))
        assertEquals(expected, shuffled.reversed().sortedWith(comparator))
    }

    @Test
    fun `parent folder comes before its own subfolders`() {
        assertTrue(folderOrder("Movies/剧A", "Movies/剧A/第1季") < 0)
        assertTrue(folderOrder("Movies/剧A/第1季", "Movies/剧A") > 0)
    }

    @Test
    fun `different show folders do not interleave by level`() {
        // 目录段比较完成后仍按段序，剧A 的全部内容都在 剧A2 之前
        assertTrue(folderOrder("Movies/剧A/第2季", "Movies/剧A2/第1季") < 0)
        assertTrue(folderOrder("Movies/剧A/第10季", "Movies/剧B/第1季") < 0)
    }

    @Test
    fun `folder path compare is a total order`() {
        val comparator = Comparator<String> { a, b -> folderOrder(a, b) }
        for (a in paths) {
            assertEquals(0, folderOrder(a, a))
            for (b in paths) {
                assertEquals(sign(folderOrder(a, b)), -sign(folderOrder(b, a)))
            }
        }
        // 传递性：任意排列排序结果一致，且再排一次不变
        val sorted = paths.sortedWith(comparator)
        assertEquals(sorted, paths.reversed().sortedWith(comparator))
        assertEquals(sorted, sorted.sortedWith(comparator))
        for (i in sorted.indices) {
            for (j in i + 1 until sorted.size) {
                assertTrue(folderOrder(sorted[i], sorted[j]) < 0)
            }
        }
    }
}

class FolderKeyTest {

    @Test
    fun `relative path trims slashes and blanks`() {
        assertEquals("Movies/剧A", folderKeyFromRelativePath("Movies/剧A/"))
        assertEquals("Movies/剧A", folderKeyFromRelativePath(" Movies/剧A/ "))
        assertEquals("Movies/剧A/Season 1", folderKeyFromRelativePath("Movies/剧A/Season 1/"))
    }

    @Test
    fun `blank relative path means ungrouped`() {
        assertEquals("", folderKeyFromRelativePath(null))
        assertEquals("", folderKeyFromRelativePath(""))
        assertEquals("", folderKeyFromRelativePath("   "))
        assertEquals("", folderKeyFromRelativePath("/"))
    }
}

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

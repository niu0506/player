package io.github.niu0506.player

import android.net.FakeUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放列表原子命令对应的纯变换。 */
class PlaylistMutationTest {

    @Test
    fun `remove matches aliases by media key`() {
        val items = listOf(
            item("content://video/1?token=old", "第1集.mp4"),
            item("content://video/2", "第2集.mp4"),
        )

        assertEquals(
            listOf(item("content://video/2", "第2集.mp4")),
            playlistWithoutUris(items, listOf("content://video/1")),
        )
    }

    @Test
    fun `restore does not duplicate an item already re-added by scan`() {
        val existing = item("content://video/1?token=new", "第1集.mp4")
        val items = listOf(existing)

        val restored = playlistWithRestoredItem(items, item("content://video/1", "旧标题"), 0)

        assertTrue(restored === items)
        assertEquals(1, restored.size)
    }

    @Test
    fun `restore inserts missing item at coerced original position`() {
        val items = listOf(item("content://video/2", "第2集.mp4"))

        val restored = playlistWithRestoredItem(items, item("content://video/1", "第1集.mp4"), 1)

        assertEquals(listOf("content://video/2", "content://video/1"), restored.map { it.uri.toString() })
    }

    @Test
    fun `external item is sorted and aliases are not added twice`() {
        val graded = listOf(item("content://video/10", "第10集.mp4"))
        val added = playlistWithExternalItem(graded, item("content://video/2", "第2集.mp4"))
        assertEquals(listOf("第2集.mp4", "第10集.mp4"), added.map { it.name })

        val alias = item("content://video/2?token=1", "第2集.mp4")
        assertTrue(playlistWithExternalItem(added, alias) === added)
    }

    @Test
    fun `duration update keeps the exact uri contract`() {
        val items = listOf(item("content://video/1", "第1集.mp4", duration = 10_000L))

        val updated = playlistWithDuration(items, FakeUri("content://video/1"), 12_000L)
        assertEquals(12_000L, updated.single().duration)
        assertTrue(playlistWithDuration(updated, FakeUri("content://video/1?x=1"), 20_000L) === updated)
    }

    @Test
    fun `external item binary insertion matches full default sort`() {
        val base = listOf(
            item("content://video/10", "第10集.mp4", duration = 30_000L, folder = "剧/第2季"),
            item("content://audio/5", "第五首.mp3", duration = 10_000L, folder = "音乐"),
            item("content://video/2", "第2集.mp4", duration = 0L, folder = "剧/第1季"),
            item("content://audio/1", "Alpha.mp3", duration = 20_000L, folder = ""),
        )
        val incoming = item("content://video/3", "第3集.mp4", duration = 15_000L, folder = "剧/第1季")
        val sorted = sortPlaylist(base)
        val inserted = playlistWithExternalItem(sorted, incoming)
        val expected = sortPlaylist(base + incoming)
        assertEquals(expected, inserted)
    }
}

/** 列表时长索引 / 查询的回归测试。 */
class PlaylistDurationIndexTest {

    @Test
    fun `index keeps only positive durations`() {
        val index = playlistDurationIndex(
            listOf(
                item("content://video/1", "第1集.mp4", 60_000),
                item("content://video/2", "第2集.mp4", 0),
            )
        )

        assertEquals(60_000L, playlistDurationFor(index, "content://video/1"))
        assertEquals(0L, playlistDurationFor(index, "content://video/2"))
        assertEquals(0L, playlistDurationFor(index, "content://video/3"))
        assertEquals(0L, playlistDurationFor(index, null))
    }

    @Test
    fun `lookup normalizes query and trailing slash like the rest of the app`() {
        val index = playlistDurationIndex(listOf(item("content://video/1", "第1集.mp4", 60_000)))

        // 播放器给出的 uri 可能带查询参数 / 尾斜杠，查询口径必须与去重、扫描匹配一致
        assertEquals(60_000L, playlistDurationFor(index, "content://video/1?foo=1"))
        assertEquals(60_000L, playlistDurationFor(index, "content://video/1/"))
    }

    @Test
    fun `duplicate keys keep the first positive duration`() {
        val index = playlistDurationIndex(
            listOf(
                item("content://video/1", "a.mp4", 60_000),
                item("content://video/1?x=1", "b.mp4", 90_000),
            )
        )

        assertEquals(60_000L, playlistDurationFor(index, "content://video/1"))
    }
}

class PlaylistScanOrderTest {

    @Test
    fun `batch removal drops missing keys and duplicates safely`() {
        val original = listOf(item("a", "a"), item("b", "b"), item("c", "c"))
        val result = playlistWithoutUris(original, listOf("a?t=1", "c", "missing"))
        assertEquals(listOf("b"), result.map { it.name })
        assertTrue(playlistWithoutUris(original, emptyList()) === original)
    }

    @Test
    fun `external item is inserted in natural order`() {
        val current = listOf(item("a", "a"), item("c", "c"))
        val sorted = playlistWithExternalItem(current, item("b", "b"))
        assertEquals(listOf("a", "b", "c"), sorted.map { it.name })
    }

    @Test
    fun `scan sorts survivors and new items naturally`() {
        val current = listOf(
            item("v1", "第3集.mkv", 60_000, "剧集"),
            item("v2", "第1集.mkv", 60_000, "剧集"),
        )
        val scanned = listOf(
            item("v1", "第3集.mkv", 60_000, "剧集"),
            item("v2", "第1集.mkv", 60_000, "剧集"),
            item("v3", "第2集.mkv", 60_000, "剧集"),
        )
        val result = reconcilePlaylist(current, scanned, emptyList(), emptySet())
        assertEquals(listOf("v2", "v3", "v1"), result.playlist.map { it.uri.toString() })
        assertEquals(1, result.addedCount)
    }

    @Test
    fun `scan removes missing items and keeps natural order`() {
        val current = listOf(
            item("v1", "c.mkv", 60_000, "剧集"),
            item("v2", "a.mkv", 60_000, "剧集"),
            item("v3", "b.mkv", 60_000, "剧集"),
        )
        val scanned = listOf(
            item("v1", "c.mkv", 60_000, "剧集"),
            item("v3", "b.mkv", 60_000, "剧集"),
        )
        val result = reconcilePlaylist(current, scanned, null, setOf("v2"))
        assertEquals(listOf("v3", "v1"), result.playlist.map { it.uri.toString() })
        assertEquals(1, result.removedCount)
        assertEquals(0, result.addedCount)
    }
}

class PlaylistSortTest {

    private fun episode(name: String, folder: String = "") =
        MediaItemData(FakeUri("content://video/$folder/$name"), name, 0L, folder)

    @Test
    fun `episodes of one folder stay together and naturally ordered`() {
        val items = listOf(
            episode("第10集.mp4", "Movies/剧B"),
            episode("第2集.mp4", "Movies/剧A"),
            episode("第1集.mp4", "Movies/剧B"),
            episode("第10集.mp4", "Movies/剧A"),
            episode("第1集.mp4", "Movies/剧A")
        )
        assertEquals(
            listOf(
                "Movies/剧A" to "第1集.mp4",
                "Movies/剧A" to "第2集.mp4",
                "Movies/剧A" to "第10集.mp4",
                "Movies/剧B" to "第1集.mp4",
                "Movies/剧B" to "第10集.mp4"
            ),
            sortPlaylist(items).map { it.folderKey to it.name }
        )
    }

    @Test
    fun `ungrouped items are placed last`() {
        val items = listOf(
            episode("散2.mp4"),
            episode("第1集.mp4", "Movies/剧A"),
            episode("散1.mp4"),
            episode("第2集.mp4", "Movies/剧A")
        )
        val sorted = sortPlaylist(items)
        assertEquals("Movies/剧A", sorted[0].folderKey)
        assertEquals("Movies/剧A", sorted[1].folderKey)
        assertTrue(sorted.drop(2).all { it.folderKey.isEmpty() })
    }

    @Test
    fun `season folders stay ascending inside one show`() {
        val items = listOf(
            episode("第1集.mp4", "Movies/剧A/第10季"),
            episode("第1集.mp4", "Movies/剧A/第2季"),
            episode("第2集.mp4", "Movies/剧A/第2季"),
            episode("第1集.mp4", "Movies/剧A/第1季"),
            episode("第10集.mp4", "Movies/剧A/第1季"),
        )
        assertEquals(
            listOf(
                "Movies/剧A/第1季" to "第1集.mp4",
                "Movies/剧A/第1季" to "第10集.mp4",
                "Movies/剧A/第2季" to "第1集.mp4",
                "Movies/剧A/第2季" to "第2集.mp4",
                "Movies/剧A/第10季" to "第1集.mp4",
            ),
            sortPlaylist(items).map { it.folderKey to it.name }
        )
    }

    @Test
    fun `chinese season files sort ascending by season value`() {
        // 复现截图里的真实数据：文件名带中文季数，无目录分组
        val items = listOf(
            episode("万妖图录传第五季.mp4"),
            episode("万妖图录传第八季.mp4"),
            episode("万妖图录传第六季.mp4"),
        )
        assertEquals(
            listOf(
                "万妖图录传第五季.mp4",
                "万妖图录传第六季.mp4",
                "万妖图录传第八季.mp4",
            ),
            sortPlaylist(items).map { it.name }
        )
    }

    @Test
    fun `chinese season folders sort ascending`() {
        val items = listOf(
            episode("第1集.mp4", "万妖图录传/第八季"),
            episode("第1集.mp4", "万妖图录传/第六季"),
            episode("第1集.mp4", "万妖图录传/第五季"),
        )
        assertEquals(
            listOf("第五季", "第六季", "第八季"),
            sortPlaylist(items).map { it.folderKey.substringAfterLast('/') }
                .distinct()
        )
    }

    @Test
    fun `sorting is independent of input order and idempotent`() {
        val items = listOf(
            episode("第3集.mp4", "Movies/剧A"),
            episode("第1集.mp4", "Movies/剧A"),
            episode("第10集.mp4", "Movies/剧B"),
            episode("第2集.mp4", "Movies/剧B")
        )
        val sorted = sortPlaylist(items)
        assertEquals(sorted, sortPlaylist(items.reversed()))
        assertEquals(sorted, sortPlaylist(sorted))
    }

    @Test
    fun `same name in one folder falls back to uri`() {
        val a = MediaItemData(FakeUri("content://video/1"), "同名.mp4", 0L, "Movies/剧A")
        val b = MediaItemData(FakeUri("content://video/2"), "同名.mp4", 0L, "Movies/剧A")
        assertTrue(comparePlaylistItems(a, b) < 0)
        assertEquals(0, comparePlaylistItems(a, a))
    }
}

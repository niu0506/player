package io.github.niu0506.player

import android.net.FakeUri
import io.github.niu0506.player.data.reconcilePlaylist
import io.github.niu0506.player.domain.PlaylistOrderMode
import io.github.niu0506.player.domain.comparePlaylistItems
import io.github.niu0506.player.domain.mergePlaylistOnLoad
import io.github.niu0506.player.domain.movePlaylistItem
import io.github.niu0506.player.domain.movePlaylistItemByKey
import io.github.niu0506.player.domain.playlistWithExternalItem
import io.github.niu0506.player.domain.playlistWithoutUris
import io.github.niu0506.player.domain.sortPlaylist
import io.github.niu0506.player.domain.sortPlaylistForMode
import io.github.niu0506.player.model.MediaItemData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistLoadMergeTest {

    @Test
    fun `stored order wins and duplicates are dropped`() {
        val stored = listOf(item("content://video/2"), item("content://video/1"))
        val scanned = listOf(item("content://video/1"), item("content://video/2"))
        assertEquals(
            listOf("content://video/2", "content://video/1"),
            mergePlaylistOnLoad(stored, scanned).map { it.uri.toString() }
        )
    }

    @Test
    fun `scanned only items are appended`() {
        val stored = listOf(item("content://video/1"))
        val scanned = listOf(item("content://video/2"))
        assertEquals(
            listOf("content://video/1", "content://video/2"),
            mergePlaylistOnLoad(stored, scanned).map { it.uri.toString() }
        )
    }

    @Test
    fun `duplicate stored entries are collapsed`() {
        val stored = listOf(item("content://video/1"), item("content://video/1"))
        assertEquals(1, mergePlaylistOnLoad(stored, emptyList()).size)
    }
}

class PlaylistLoadOrderTest {

    @Test
    fun `stale stored order is re-sorted on load`() {
        // 库里存的是旧比较器排出来的顺序：第10季压在第2季前面
        val stored = listOf(
            item("content://video/a", "第1集.mp4", 0L, "Movies/剧A/第10季"),
            item("content://video/b", "第1集.mp4", 0L, "Movies/剧A/第1季"),
            item("content://video/c", "第1集.mp4", 0L, "Movies/剧A/第2季"),
        )
        val scanned = listOf(
            item("content://video/d", "第1集.mp4", 0L, "Movies/剧A/第3季"),
        )
        assertEquals(
            listOf("第1季", "第2季", "第3季", "第10季"),
            sortPlaylist(mergePlaylistOnLoad(stored, scanned))
                .map { it.folderKey.substringAfterLast('/') }
        )
    }

    @Test
    fun `load keeps stored order for equal items`() {
        // 名称与目录完全相同时由 uri 兜底，库内先后不影响结果（保证顺序确定）
        val stored = listOf(
            item("content://video/2", "同名.mp4", 0L, "Movies/剧A"),
            item("content://video/1", "同名.mp4", 0L, "Movies/剧A"),
        )
        val expected = listOf("content://video/1", "content://video/2")
        assertEquals(expected, sortPlaylist(mergePlaylistOnLoad(stored, emptyList())).map { it.uri.toString() })
        assertEquals(expected, sortPlaylist(mergePlaylistOnLoad(stored.reversed(), emptyList())).map { it.uri.toString() })
    }

    @Test
    fun `load is idempotent`() {
        val stored = listOf(
            item("content://video/a", "第10集.mp4", 0L, "Movies/剧A/第10季"),
            item("content://video/b", "第2集.mp4", 0L, "Movies/剧A/第2季"),
        )
        val first = sortPlaylist(mergePlaylistOnLoad(stored, emptyList()))
        assertEquals(first, sortPlaylist(mergePlaylistOnLoad(first, emptyList())))
    }
}

class PlaylistOrderModeTest {

    private val items = listOf(
        media("u1", "第10集.mkv", 120_000, "剧集/第1季"),
        media("u2", "第2集.mkv", 60_000, "剧集/第1季"),
        media("u3", "Alpha.mp3", 300_000, "音乐"),
        media("u4", "未知.mp3", 0, "音乐"),
    )

    @Test
    fun `default mode keeps folder then natural name order`() {
        assertEquals(
            listOf("u2", "u1", "u3", "u4"),
            sortPlaylistForMode(items, PlaylistOrderMode.DEFAULT).map { it.uri.toString() },
        )
    }

    @Test
    fun `manual mode preserves the given order`() {
        val manual = listOf(items[2], items[3], items[0], items[1])
        assertEquals(manual, sortPlaylistForMode(manual, PlaylistOrderMode.MANUAL))
    }

    @Test
    fun `unknown stored mode falls back to default`() {
        assertEquals(PlaylistOrderMode.DEFAULT, PlaylistOrderMode.fromKey(null))
        assertEquals(PlaylistOrderMode.DEFAULT, PlaylistOrderMode.fromKey("garbage"))
        assertEquals(PlaylistOrderMode.DEFAULT, PlaylistOrderMode.fromKey("NAME"))
        assertEquals(PlaylistOrderMode.DEFAULT, PlaylistOrderMode.fromKey("DURATION"))
        assertEquals(PlaylistOrderMode.MANUAL, PlaylistOrderMode.fromKey("MANUAL"))
    }

    @Test
    fun `move item uses final position semantics`() {
        val original = listOf("a", "b", "c", "d").mapIndexed { i, s -> media("u$i", s) }
        // 0 -> 2：移除 A 后插到最终下标 2
        assertEquals(
            listOf("b", "c", "a", "d"),
            movePlaylistItem(original, 0, 2).map { it.name },
        )
        // 3 -> 1
        assertEquals(
            listOf("a", "d", "b", "c"),
            movePlaylistItem(original, 3, 1).map { it.name },
        )
        // 3 -> 0：移到队首
        assertEquals(
            listOf("d", "a", "b", "c"),
            movePlaylistItem(original, 3, 0).map { it.name },
        )
    }

    @Test
    fun `invalid or identity moves return same instance`() {
        val original = listOf(media("u0", "a"), media("u1", "b"))
        assertTrue(movePlaylistItem(original, 0, 0) === original)
        assertTrue(movePlaylistItem(original, -1, 1) === original)
        assertTrue(movePlaylistItem(original, 0, 2) === original)
        assertTrue(movePlaylistItemByKey(original, "missing", "u1") === original)
    }

    @Test
    fun `move by key matches normalized uri`() {
        val original = listOf(media("content://x/a?token=1", "a"), media("content://x/b", "b"), media("content://x/c", "c"))
        val moved = movePlaylistItemByKey(original, "content://x/c", "content://x/a/")
        assertEquals(listOf("c", "a", "b"), moved.map { it.name })
    }

    @Test
    fun `batch removal drops missing keys and duplicates safely`() {
        val original = listOf(media("a", "a"), media("b", "b"), media("c", "c"))
        val result = playlistWithoutUris(original, listOf("a?t=1", "c", "missing"))
        assertEquals(listOf("b"), result.map { it.name })
        assertTrue(playlistWithoutUris(original, emptyList()) === original)
    }

    @Test
    fun `external item appends at end in manual mode and sorts otherwise`() {
        val manual = listOf(media("a", "a"), media("c", "c"))
        val appended = playlistWithExternalItem(manual, media("b", "b"), PlaylistOrderMode.MANUAL)
        assertEquals(listOf("a", "c", "b"), appended.map { it.name })
        val sorted = playlistWithExternalItem(manual, media("b", "b"))
        assertEquals(listOf("a", "b", "c"), sorted.map { it.name })
    }

    @Test
    fun `scan keeps manual order and appends new items`() {
        val current = listOf(
            media("v1", "第3集.mkv", 60_000, "剧集"),
            media("v2", "第1集.mkv", 60_000, "剧集"),
        )
        val scanned = listOf(
            media("v1", "第3集.mkv", 60_000, "剧集"),
            media("v2", "第1集.mkv", 60_000, "剧集"),
            media("v3", "第2集.mkv", 60_000, "剧集"),
        )
        val result = reconcilePlaylist(current, scanned, emptyList(), emptySet(), PlaylistOrderMode.MANUAL)
        assertEquals(listOf("v1", "v2", "v3"), result.playlist.map { it.uri.toString() })
        assertEquals(1, result.addedCount)
    }

    @Test
    fun `scan removes missing items without disturbing manual order of survivors`() {
        val current = listOf(
            media("v1", "c.mkv", 60_000, "剧集"),
            media("v2", "a.mkv", 60_000, "剧集"),
            media("v3", "b.mkv", 60_000, "剧集"),
        )
        val scanned = listOf(
            media("v1", "c.mkv", 60_000, "剧集"),
            media("v3", "b.mkv", 60_000, "剧集"),
        )
        val result = reconcilePlaylist(current, scanned, null, setOf("v2"), PlaylistOrderMode.MANUAL)
        assertEquals(listOf("v1", "v3"), result.playlist.map { it.uri.toString() })
        assertEquals(1, result.removedCount)
        assertEquals(0, result.addedCount)
    }

    @Test
    fun `scan default mode behavior is unchanged`() {
        val current = listOf(media("v2", "a.mkv", 60_000, "剧集"))
        val scanned = listOf(
            media("v2", "a.mkv", 60_000, "剧集"),
            media("v1", "b.mkv", 60_000, "剧集"),
        )
        val result = reconcilePlaylist(current, scanned, null, emptySet())
        assertEquals(listOf("v2", "v1"), result.playlist.map { it.uri.toString() })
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

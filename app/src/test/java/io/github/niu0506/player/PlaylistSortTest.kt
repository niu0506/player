package io.github.niu0506.player

import android.net.FakeUri
import io.github.niu0506.player.domain.comparePlaylistItems
import io.github.niu0506.player.domain.sortPlaylist
import io.github.niu0506.player.model.MediaItemData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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

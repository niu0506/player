package io.github.niu0506.player

import io.github.niu0506.player.domain.mergePlaylistOnLoad
import io.github.niu0506.player.domain.sortPlaylist
import org.junit.Assert.assertEquals
import org.junit.Test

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

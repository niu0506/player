package io.github.niu0506.player

import android.net.FakeUri
import io.github.niu0506.player.domain.PlaylistOrderMode
import io.github.niu0506.player.domain.playlistWithDuration
import io.github.niu0506.player.domain.playlistWithExternalItem
import io.github.niu0506.player.domain.playlistWithRestoredItem
import io.github.niu0506.player.domain.playlistWithoutUri
import io.github.niu0506.player.domain.sortPlaylistForMode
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
            playlistWithoutUri(items, FakeUri("content://video/1")),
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
    fun `external item binary insertion matches full sort in every sorted mode`() {
        val base = listOf(
            item("content://video/10", "第10集.mp4", duration = 30_000L, folder = "剧/第2季"),
            item("content://audio/5", "第五首.mp3", duration = 10_000L, folder = "音乐"),
            item("content://video/2", "第2集.mp4", duration = 0L, folder = "剧/第1季"),
            item("content://audio/1", "Alpha.mp3", duration = 20_000L, folder = ""),
        )
        val incoming = item("content://video/3", "第3集.mp4", duration = 15_000L, folder = "剧/第1季")
        for (mode in listOf(
            PlaylistOrderMode.DEFAULT,
            PlaylistOrderMode.NAME,
            PlaylistOrderMode.DURATION,
        )) {
            val sorted = sortPlaylistForMode(base, mode)
            val inserted = playlistWithExternalItem(sorted, incoming, mode)
            val expected = sortPlaylistForMode(base + incoming, mode)
            assertEquals("mode=$mode", expected, inserted)
        }
    }
}

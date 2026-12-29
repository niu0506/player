package io.github.niu0506.player

import android.net.FakeUri
import io.github.niu0506.player.data.PlaylistItemEntity
import io.github.niu0506.player.data.toPlaylistEntities
import io.github.niu0506.player.domain.PlaylistOrderMode
import io.github.niu0506.player.domain.PlaylistPersistDiff
import io.github.niu0506.player.domain.diffPlaylistEntities
import io.github.niu0506.player.domain.playlistDurationFor
import io.github.niu0506.player.domain.playlistDurationIndex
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
    fun `external item binary insertion matches full default sort`() {
        val base = listOf(
            item("content://video/10", "第10集.mp4", duration = 30_000L, folder = "剧/第2季"),
            item("content://audio/5", "第五首.mp3", duration = 10_000L, folder = "音乐"),
            item("content://video/2", "第2集.mp4", duration = 0L, folder = "剧/第1季"),
            item("content://audio/1", "Alpha.mp3", duration = 20_000L, folder = ""),
        )
        val incoming = item("content://video/3", "第3集.mp4", duration = 15_000L, folder = "剧/第1季")
        val sorted = sortPlaylistForMode(base, PlaylistOrderMode.DEFAULT)
        val inserted = playlistWithExternalItem(sorted, incoming, PlaylistOrderMode.DEFAULT)
        val expected = sortPlaylistForMode(base + incoming, PlaylistOrderMode.DEFAULT)
        assertEquals(expected, inserted)
    }
}

/** 播放列表增量落盘只处理真正变化的行。 */
class PlaylistPersistDiffTest {

    private fun entity(
        uri: String,
        name: String = uri,
        duration: Long = 0L,
        sortOrder: Int = 0,
        folder: String = "",
    ) = PlaylistItemEntity(uri, name, duration, sortOrder, folder)

    @Test
    fun `identical snapshots produce no database work`() {
        val snapshot = listOf(entity("a"), entity("b", sortOrder = 1))
        assertEquals(PlaylistPersistDiff(emptySet(), emptyList()), diffPlaylistEntities(snapshot, snapshot))
    }

    @Test
    fun `added changed and removed rows are isolated`() {
        val before = listOf(
            entity("a", duration = 10, sortOrder = 0),
            entity("b", sortOrder = 1),
            entity("c", sortOrder = 2),
        )
        val after = listOf(
            entity("a", duration = 10, sortOrder = 0),
            entity("b", duration = 20, sortOrder = 1),
            entity("d", sortOrder = 2),
        )
        val diff = diffPlaylistEntities(before, after)
        assertEquals(setOf("c"), diff.deletes)
        assertEquals(listOf(after[1], after[2]), diff.upserts)
    }

    @Test
    fun `reorder only upserts rows whose index changed`() {
        val before = listOf(entity("a", sortOrder = 0), entity("b", sortOrder = 1), entity("c", sortOrder = 2))
        val after = listOf(entity("b", sortOrder = 0), entity("a", sortOrder = 1), entity("c", sortOrder = 2))
        val diff = diffPlaylistEntities(before, after)
        assertTrue(diff.deletes.isEmpty())
        assertEquals(listOf("b", "a"), diff.upserts.map { it.uri })
    }

    @Test
    fun `entities use stable indices as sort order`() {
        val entities = toPlaylistEntities(
            listOf(
                item("content://video/2", "第2集", duration = 20, folder = "剧"),
                item("content://video/1", "第1集", duration = 10, folder = "剧"),
            )
        )
        assertEquals(listOf(0, 1), entities.map { it.sortOrder })
        assertEquals(listOf("第2集", "第1集"), entities.map { it.name })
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

package io.github.niu0506.player

import io.github.niu0506.player.data.PlaylistItemEntity
import io.github.niu0506.player.data.toPlaylistEntities
import io.github.niu0506.player.domain.PlaylistPersistDiff
import io.github.niu0506.player.domain.diffPlaylistEntities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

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

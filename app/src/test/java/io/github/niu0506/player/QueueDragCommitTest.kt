package io.github.niu0506.player

import android.net.FakeUri
import io.github.niu0506.player.domain.movePlaylistItemByKey
import io.github.niu0506.player.domain.queueDragAnchorIndex
import io.github.niu0506.player.model.MediaItemData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueDragCommitTest {

    private fun media(uri: String, name: String) = MediaItemData(FakeUri(uri), name)

    /** 对 4 项列表枚举所有「起点 + 最多 4 次任意换位」的拖拽路径。 */
    @Test
    fun `committed order matches ui order for every drag path`() {
        val original = listOf("A", "B", "C", "D")
        var pathCount = 0
        var mismatchCount = 0

        fun verify(start: Int, moves: List<Int>) {
            val local = original.toMutableList()
            val dragged = original[start]
            for (target in moves) {
                val from = local.indexOf(dragged)
                local.removeAt(from)
                local.add(target, dragged)
            }
            val finalIndex = local.indexOf(dragged)
            if (finalIndex == start) return
            pathCount++
            val anchorIndex = queueDragAnchorIndex(start, finalIndex) ?: return
            val anchorKey = local[anchorIndex]
            val repoItems = original.map { media("u$it", it) }
            val saved = movePlaylistItemByKey(repoItems, "u$dragged", "u$anchorKey")
                .map { it.name }
            if (saved != local) mismatchCount++
        }

        fun walk(start: Int, current: Int, moves: MutableList<Int>, remaining: Int) {
            verify(start, moves)
            if (remaining == 0) return
            for (target in original.indices) {
                if (target == current) continue
                moves.add(target)
                walk(start, target, moves, remaining - 1)
                moves.removeAt(moves.lastIndex)
            }
        }

        for (start in original.indices) walk(start, start, mutableListOf(), 4)

        assertTrue(pathCount > 300)
        assertEquals(0, mismatchCount)
    }

    @Test
    fun `reverse drag uses final neighbour as anchor`() {
        assertEquals(0, queueDragAnchorIndex(from = 0, to = 1))
        val original = listOf("A", "B", "C", "D").map { media("u$it", it) }
        assertEquals(
            listOf("B", "A", "C", "D"),
            movePlaylistItemByKey(original, "uA", "uB").map { it.name },
        )
    }

    @Test
    fun `invalid drag positions have no anchor`() {
        assertNull(queueDragAnchorIndex(1, 1))
        assertNull(queueDragAnchorIndex(-1, 0))
        assertNull(queueDragAnchorIndex(0, -1))
    }
}

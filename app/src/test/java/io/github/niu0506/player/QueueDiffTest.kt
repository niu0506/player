package io.github.niu0506.player

import io.github.niu0506.player.domain.QueueEdit
import io.github.niu0506.player.domain.QueueItemSnapshot
import io.github.niu0506.player.domain.contiguousAddEnd
import io.github.niu0506.player.domain.fallbackQueueStartIndex
import io.github.niu0506.player.domain.planQueueDiff
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QueueDiffTest {

    private fun snap(uri: String, title: String = uri) = QueueItemSnapshot(uri, title)

    private fun applyEdits(
        current: List<QueueItemSnapshot>,
        target: List<QueueItemSnapshot>,
        edits: List<QueueEdit>,
    ): List<QueueItemSnapshot> {
        val working = current.toMutableList()
        for (edit in edits) {
            when (edit) {
                is QueueEdit.Add -> working.add(edit.index, target[edit.index])
                is QueueEdit.Remove -> working.removeAt(edit.index)
                is QueueEdit.Move -> working.add(edit.toIndex, working.removeAt(edit.fromIndex))
                is QueueEdit.Replace -> working[edit.index] = target[edit.index]
            }
        }
        return working
    }

    private fun assertPlanTransforms(
        current: List<QueueItemSnapshot>,
        target: List<QueueItemSnapshot>,
        currentUri: String? = null,
    ) {
        val plan = planQueueDiff(current, target, currentUri)
        assertFalse("当前项仍在目标中时不应整体重建", plan.requiresFullReset)
        assertEquals(target, applyEdits(current, target, plan.edits))
    }

    @Test
    fun `equal queues need no edits`() {
        val queue = listOf(snap("a"), snap("b"))
        val plan = planQueueDiff(queue, queue, "a")

        assertTrue(plan.edits.isEmpty())
        assertFalse(plan.requiresFullReset)
    }

    @Test
    fun `inserts item at target position`() {
        assertPlanTransforms(
            listOf(snap("a"), snap("c")),
            listOf(snap("a"), snap("b"), snap("c")),
            currentUri = "a",
        )
    }

    @Test
    fun `removes item missing from target`() {
        assertPlanTransforms(
            listOf(snap("a"), snap("b"), snap("c")),
            listOf(snap("a"), snap("c")),
            currentUri = "a",
        )
    }

    @Test
    fun `moves item to new position`() {
        assertPlanTransforms(
            listOf(snap("a"), snap("b"), snap("c")),
            listOf(snap("c"), snap("a"), snap("b")),
            currentUri = "a",
        )
    }

    @Test
    fun `insert before current keeps current item`() {
        val plan = planQueueDiff(
            listOf(snap("a"), snap("b")),
            listOf(snap("x"), snap("a"), snap("b")),
            currentUri = "a",
        )

        assertFalse(plan.requiresFullReset)
        assertEquals(listOf(QueueEdit.Add(0)), plan.edits)
    }

    @Test
    fun `title only change uses replace`() {
        val plan = planQueueDiff(
            listOf(snap("a", "旧标题")),
            listOf(snap("a", "新标题")),
            currentUri = "a",
        )

        assertFalse(plan.requiresFullReset)
        assertEquals(listOf(QueueEdit.Replace(0)), plan.edits)
    }

    @Test
    fun `reorder and title changes apply in order`() {
        assertPlanTransforms(
            listOf(snap("a", "旧 A"), snap("b", "旧 B")),
            listOf(snap("b", "新 B"), snap("a", "新 A")),
            currentUri = "a",
        )
    }

    @Test
    fun `current item removed requires full reset`() {
        val plan = planQueueDiff(
            listOf(snap("a"), snap("b")),
            listOf(snap("b")),
            currentUri = "a",
        )

        assertTrue(plan.requiresFullReset)
        assertTrue(plan.edits.isEmpty())
    }

    @Test
    fun `empty queue fills from target`() {
        assertPlanTransforms(
            emptyList(),
            listOf(snap("a"), snap("b")),
            currentUri = null,
        )
    }

    @Test
    fun `empty target removes everything`() {
        assertPlanTransforms(
            listOf(snap("a"), snap("b")),
            emptyList(),
            currentUri = null,
        )
    }

    @Test
    fun `duplicate uris still reach target order`() {
        assertPlanTransforms(
            listOf(snap("a"), snap("b"), snap("a")),
            listOf(snap("a"), snap("a")),
            currentUri = "a",
        )
    }

    @Test
    fun `non adjacent add edits are not merged into one insertion`() {
        val plan = planQueueDiff(
            listOf(snap("a"), snap("c")),
            listOf(snap("a"), snap("b"), snap("c"), snap("d")),
            currentUri = "a",
        )

        assertEquals(listOf(QueueEdit.Add(1), QueueEdit.Add(3)), plan.edits)
        // 第二个 Add 的下标是 3，不是第一个 Add 的下标加已插入条数（2），不能合并。
        assertEquals(1, contiguousAddEnd(plan.edits, 0))
        assertEquals(2, contiguousAddEnd(plan.edits, 1))
    }

    @Test
    fun `contiguous add edits form one insertion group`() {
        val plan = planQueueDiff(
            emptyList(),
            listOf(snap("a"), snap("b"), snap("c")),
            currentUri = null,
        )

        assertEquals(listOf(QueueEdit.Add(0), QueueEdit.Add(1), QueueEdit.Add(2)), plan.edits)
        assertEquals(3, contiguousAddEnd(plan.edits, 0))
    }

    @Test
    fun `fallback queue start index keeps the old successor`() {
        val old = listOf("a", "b", "c", "d")
        assertEquals(
            1,
            fallbackQueueStartIndex(oldQueueUris = old, currentIndex = 1, targetUris = listOf("a", "d")),
        )
        assertEquals(
            1,
            fallbackQueueStartIndex(oldQueueUris = old, currentIndex = 2, targetUris = listOf("a", "b")),
        )
        assertEquals(
            0,
            fallbackQueueStartIndex(oldQueueUris = old, currentIndex = 0, targetUris = listOf("b", "c")),
        )
        assertEquals(
            0,
            fallbackQueueStartIndex(oldQueueUris = old, currentIndex = -1, targetUris = listOf("a")),
        )
        assertEquals(
            0,
            fallbackQueueStartIndex(oldQueueUris = old, currentIndex = 1, targetUris = emptyList()),
        )
    }
}

/** 队列差分与适配器统一使用媒体身份键。 */
class QueueDiffMediaKeyTest {

    private fun snap(uri: String, title: String? = uri) = QueueItemSnapshot(uri, title)

    @Test
    fun `equivalent uri aliases do not rebuild or edit the queue`() {
        val current = listOf(
            snap("content://video/1?token=old", "第1集.mp4"),
            snap("content://video/2", "第2集.mp4"),
        )
        val target = listOf(
            snap("content://video/1", "第1集.mp4"),
            snap("content://video/2", "第2集.mp4"),
        )

        val plan = planQueueDiff(current, target, "content://video/1?token=old")

        assertFalse(plan.requiresFullReset)
        assertTrue(plan.edits.isEmpty())
    }

    @Test
    fun `current item remains safe when target only carries its canonical uri`() {
        val plan = planQueueDiff(
            current = listOf(snap("content://video/1?token=old")),
            target = listOf(snap("content://video/1")),
            currentUri = "content://video/1?token=old",
        )

        assertFalse(plan.requiresFullReset)
    }
}

package io.github.niu0506.player

import io.github.niu0506.player.domain.QueueItemSnapshot
import io.github.niu0506.player.domain.planQueueDiff
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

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

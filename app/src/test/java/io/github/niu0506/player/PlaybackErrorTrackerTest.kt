package io.github.niu0506.player

import io.github.niu0506.player.domain.PlaybackErrorTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放失败轮次状态机：别名归一、从中间开始与回绕。 */
class PlaybackErrorTrackerTest {

    @Test
    fun `all failed items exhaust the queue even when player reports raw aliases`() {
        val tracker = PlaybackErrorTracker()
        val items = listOf(
            "content://video/1?token=1",
            "content://video/2",
            "content://video/3",
        )

        tracker.recordFailure("content://video/1")
        val first = tracker.planNext(items, hasNext = true, nextIndex = 1, repeatOne = false)
        assertEquals(1, first.nextIndex)
        assertFalse(first.exhausted)

        tracker.recordFailure("content://video/2?token=2")
        val second = tracker.planNext(items, hasNext = true, nextIndex = 2, repeatOne = false)
        assertEquals(2, second.nextIndex)
        assertFalse(second.exhausted)

        tracker.recordFailure("content://video/3")
        val last = tracker.planNext(items, hasNext = true, nextIndex = 2, repeatOne = false)
        assertEquals(-1, last.nextIndex)
        assertTrue(last.exhausted)
    }

    @Test
    fun `starting in the middle wraps to earlier untried items`() {
        val tracker = PlaybackErrorTracker()
        val items = listOf("1", "2", "3")

        tracker.recordFailure("2")
        tracker.recordFailure("3")
        val decision = tracker.planNext(items, hasNext = false, nextIndex = -1, repeatOne = false)

        assertEquals(0, decision.nextIndex)
        assertFalse(decision.exhausted)
    }

    @Test
    fun `reset clears both attempted items and attempt fallback`() {
        val tracker = PlaybackErrorTracker()
        tracker.recordFailure("1")
        tracker.reset()

        val decision = tracker.planNext(listOf("1"), hasNext = false, nextIndex = -1, repeatOne = false)

        assertEquals(0, decision.nextIndex)
        assertFalse(decision.exhausted)
    }
}

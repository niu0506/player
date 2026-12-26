package io.github.niu0506.player

import io.github.niu0506.player.domain.firstUntriedIndex
import io.github.niu0506.player.model.MediaKey
import io.github.niu0506.player.playback.isPlaylistExhausted
import io.github.niu0506.player.playback.planErrorSkip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 「整份列表都无法播放」判定与出错跳项的回归测试。 */
class ErrorSkipPlanTest {

    @Test
    fun `list is exhausted only after every item has been attempted`() {
        assertFalse(isPlaylistExhausted(itemCount = 5, attemptedCount = 3, attempts = 3))
        assertFalse(isPlaylistExhausted(itemCount = 5, attemptedCount = 4, attempts = 4))
        assertTrue(isPlaylistExhausted(itemCount = 5, attemptedCount = 5, attempts = 5))
    }

    @Test
    fun `attempt bound converges when no uri can be collected`() {
        // uri 为 null 时集合不增长，靠尝试次数收敛，避免无限跳项
        assertFalse(isPlaylistExhausted(itemCount = 3, attemptedCount = 0, attempts = 2))
        assertTrue(isPlaylistExhausted(itemCount = 3, attemptedCount = 0, attempts = 3))
    }

    @Test
    fun `empty queue is never exhausted`() {
        assertFalse(isPlaylistExhausted(itemCount = 0, attemptedCount = 0, attempts = 0))
    }

    @Test
    fun `skip follows the queue forward while items remain`() {
        assertEquals(
            4,
            planErrorSkip(
                exhausted = false,
                hasNext = true,
                nextIndex = 4,
                repeatOne = false,
                untriedIndex = 0,
            ),
        )
    }

    @Test
    fun `skip wraps to the first untried item at the end of the queue`() {
        // 从列表中间开始播、后面全失败时回到前面没试过的条目继续：
        // 否则「整份列表都无法播放」永远不成立，阻断弹窗不会出现
        assertEquals(
            0,
            planErrorSkip(
                exhausted = false,
                hasNext = false,
                nextIndex = -1,
                repeatOne = false,
                untriedIndex = 0,
            ),
        )
    }

    @Test
    fun `repeat one never wraps to another item`() {
        assertEquals(
            -1,
            planErrorSkip(
                exhausted = false,
                hasNext = false,
                nextIndex = -1,
                repeatOne = true,
                untriedIndex = 0,
            ),
        )
    }

    @Test
    fun `exhausted list stops skipping`() {
        assertEquals(
            -1,
            planErrorSkip(
                exhausted = true,
                hasNext = true,
                nextIndex = 4,
                repeatOne = false,
                untriedIndex = 0,
            ),
        )
    }

    @Test
    fun `first untried index skips attempted items`() {
        assertEquals(0, firstUntriedIndex(listOf("a", "b"), emptySet()))
        assertEquals(1, firstUntriedIndex(listOf("a", "b"), setOf(MediaKey("a"))))
        assertEquals(
            1,
            firstUntriedIndex(listOf("a", "b", "c"), setOf(MediaKey("a"), MediaKey("c"))),
        )
        assertEquals(
            -1,
            firstUntriedIndex(listOf("a", "b"), setOf(MediaKey("a"), MediaKey("b"))),
        )
        assertEquals(-1, firstUntriedIndex(emptyList(), emptySet()))
    }

    @Test
    fun `item without uri still counts as untried`() {
        // 拿不到 uri 的条目仍需尝试，否则永远无法计入失败覆盖
        assertEquals(1, firstUntriedIndex(listOf("a", null), setOf(MediaKey("a"))))
    }
}

package io.github.niu0506.player

import io.github.niu0506.player.playback.ProgressCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** ProgressCache 的 key 统一到 MediaKey，删除抑制不被别名绕过。 */
class ProgressCacheMediaKeyTest {

    @Test
    fun `cache writes under canonical key`() {
        val progress = ProgressCache()
        progress.cache("content://audio/1?token=old", 10_000L, 60_000L)

        assertEquals(mapOf("content://audio/1" to 10_000L), progress.writes())
    }

    @Test
    fun `drop suppresses alias rewrites for the current item`() {
        val progress = ProgressCache()
        progress.cache("content://audio/1?token=old", 10_000L, 60_000L)
        progress.drop(listOf("content://audio/1?token=new"), currentUri = "content://audio/1?player=1")

        progress.cache("content://audio/1", 20_000L, 60_000L)

        assertTrue(progress.writes().isEmpty())
    }

    @Test
    fun `pending drop is retained while any canonical alias remains in queue`() {
        val progress = ProgressCache()
        progress.drop(listOf("u?x=1"), currentUri = "u")

        progress.retainPending(setOf("u?another=2"))

        progress.cache("u", 20_000L, 60_000L)
        assertTrue(progress.writes().isEmpty())
    }
}

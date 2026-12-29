package io.github.niu0506.player

import io.github.niu0506.player.playback.ProgressCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProgressCacheTest {

    private fun newCache(uri: String = "u", position: Long = 10_000, duration: Long = 60_000) =
        ProgressCache().apply { cache(uri, position, duration) }

    @Test
    fun `stored position becomes a write`() {
        val progress = newCache()

        assertEquals(mapOf("u" to 10_000L), progress.writes())
    }

    @Test
    fun `position inside the tail is stored as a completion marker`() {
        val progress = newCache(position = 59_000)

        assertEquals(mapOf("u" to 60_000L), progress.writes())
        assertTrue(progress.pendingRemovals().isEmpty())
    }

    @Test
    fun `completion marker is cached in list duration units`() {
        val progress = ProgressCache()
        progress.cache("u", positionMs = 59_000, durationMs = 60_000, markerDurationMs = 65_000)

        assertEquals(mapOf("u" to 65_000L), progress.writes())
    }

    @Test
    fun `pending changes report writes and removals`() {
        val progress = ProgressCache()
        progress.cache("u", 10_000, 60_000)

        assertTrue(progress.hasPendingChanges())

        progress.markPersisted(progress.snapshot(), progress.pendingRemovals())
        assertFalse(progress.hasPendingChanges())

        progress.clear("u")
        assertTrue(progress.hasPendingChanges())
    }

    @Test
    fun `failed persist keeps pending changes for the retry ticker`() {
        val progress = newCache()
        progress.markPersisted(progress.snapshot(), emptyMap())
        progress.cache("u", 20_000, 60_000)

        progress.markFailed()

        assertTrue(progress.hasPendingChanges())
    }

    @Test
    fun `zero position is skipped`() {
        val progress = newCache(position = 0)

        assertTrue(progress.writes().isEmpty())
        assertTrue(progress.pendingRemovals().isEmpty())
    }

    @Test
    fun `dropped current item is not recached until it leaves the queue`() {
        val progress = newCache()
        progress.drop(listOf("u"), currentUri = "u")

        progress.cache("u", 20_000, 60_000)
        assertTrue(progress.writes().isEmpty())
        assertTrue(progress.hasPendingDrops())

        progress.retainPending(emptySet())
        progress.cache("u", 30_000, 60_000)
        assertEquals(mapOf("u" to 30_000L), progress.writes())
    }

    @Test
    fun `dropping a non current item does not suppress it`() {
        val progress = newCache()
        progress.drop(listOf("u"), currentUri = "other")

        progress.cache("u", 20_000, 60_000)
        assertEquals(mapOf("u" to 20_000L), progress.writes())
    }

    @Test
    fun `writes skip positions already persisted`() {
        val progress = newCache()
        progress.markPersisted(progress.snapshot(), emptyMap())

        assertTrue(progress.writes().isEmpty())

        progress.cache("u", 20_000, 60_000)
        assertEquals(mapOf("u" to 20_000L), progress.writes())
    }

    @Test
    fun `successful persist clears submitted removals`() {
        val progress = newCache()
        progress.clear("u")

        progress.markPersisted(progress.snapshot(), progress.pendingRemovals())

        assertTrue(progress.pendingRemovals().isEmpty())
    }

    @Test
    fun `removal re-created during in flight write survives the callback`() {
        val progress = newCache()
        progress.clear("u")
        // 提交这一版删除（快照带着它的版本号）
        val submitted = progress.pendingRemovals()

        // 提交之后同一个 uri 又被清了一次（例如用户再次显式回到开头）
        progress.clear("u")
        progress.markPersisted(progress.snapshot(), submitted)

        // 旧回调只能清掉它提交时那一版，不能吃掉新的这笔删除，
        // 否则磁盘上仍留着进度、重启后复活
        assertEquals(setOf("u"), progress.pendingRemovals().keys)
    }

    @Test
    fun `failed persist keeps removals for a retry`() {
        val progress = newCache()
        progress.clear("u")

        progress.markFailed()

        assertEquals(setOf("u"), progress.pendingRemovals().keys)
    }

    @Test
    fun `drop removes cached value and snapshot entry`() {
        val progress = newCache()
        progress.markPersisted(progress.snapshot(), emptyMap())
        progress.drop(listOf("u"), currentUri = null)

        progress.cache("u", 20_000, 60_000)
        assertEquals(mapOf("u" to 20_000L), progress.writes())
    }

    @Test
    fun `clearAllPendingDrops releases all suppression`() {
        val progress = newCache()
        progress.drop(listOf("u"), currentUri = "u")
        progress.clearAllPendingDrops()

        progress.cache("u", 20_000, 60_000)
        assertEquals(mapOf("u" to 20_000L), progress.writes())
    }

    @Test
    fun `drop during in flight write is not resurrected by stale snapshot`() {
        val progress = newCache()
        val snapshot = progress.snapshot()

        progress.drop(listOf("u"), currentUri = null)
        progress.markPersisted(snapshot, emptyMap())
        progress.cache("u", 10_000, 60_000)

        assertEquals(mapOf("u" to 10_000L), progress.writes())
    }

    @Test
    fun `clear during in flight write is not resurrected by stale snapshot`() {
        val progress = newCache()
        val snapshot = progress.snapshot()

        progress.clear("u")
        progress.markPersisted(snapshot, emptyMap())
        progress.cache("u", 10_000, 60_000)

        assertEquals(mapOf("u" to 10_000L), progress.writes())
    }

    @Test
    fun `clearAll removes every cached state`() {
        val progress = newCache()
        progress.markPersisted(progress.snapshot(), emptyMap())
        progress.clearAll()

        assertTrue(progress.writes().isEmpty())
        assertFalse(progress.hasPendingChanges())
        assertFalse(progress.hasPendingDrops())

        progress.cache("u", 10_000, 60_000)
        assertEquals(mapOf("u" to 10_000L), progress.writes())
    }
}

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

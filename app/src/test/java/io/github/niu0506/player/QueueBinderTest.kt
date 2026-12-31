package io.github.niu0506.player

import android.net.FakeUri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 播放队列绑定：差分重建、当前项保留/重定位、选中播放、待播补播与断点恢复。 */
class QueueBinderTest {

    private data class SetCall(
        val items: List<MediaItemData>,
        val startIndex: Int,
        val positionMs: Long?,
    )

    private class FakeQueue(
        initial: List<MediaItemData> = emptyList(),
        initialIndex: Int = if (initial.isEmpty()) -1 else 0,
        initialPosition: Long = 0L,
    ) : QueueCommands {
        val items = initial.toMutableList()
        val setCalls = mutableListOf<SetCall>()
        val addedCalls = mutableListOf<Pair<Int, List<MediaItemData>>>()
        val removedIndices = mutableListOf<Int>()
        val moves = mutableListOf<Pair<Int, Int>>()
        val replaced = mutableListOf<Pair<Int, MediaItemData>>()
        val seekCalls = mutableListOf<Pair<Int, Long>>()
        val defaultSeekCalls = mutableListOf<Int>()
        var playCalls = 0

        override var currentIndex: Int = initialIndex
        override var currentPosition: Long = initialPosition
        override var isEnded: Boolean = false
        override var playWhenReady: Boolean = false
        override var isPlaying: Boolean = false

        override val itemCount: Int get() = items.size
        override val currentUri: String? get() = items.getOrNull(currentIndex)?.uri?.toString()
        override val hasCurrentItem: Boolean get() = currentIndex in items.indices

        override fun uriAt(index: Int): String? = items.getOrNull(index)?.uri?.toString()

        override fun titleAt(index: Int): String? = items.getOrNull(index)?.name

        override fun setItems(items: List<MediaItemData>, startIndex: Int, positionMs: Long?) {
            setCalls += SetCall(items.toList(), startIndex, positionMs)
            this.items.clear()
            this.items.addAll(items)
            if (startIndex >= 0 && this.items.isNotEmpty()) {
                currentIndex = startIndex.coerceIn(0, this.items.lastIndex)
                currentPosition = positionMs ?: 0L
            } else if (this.items.isEmpty()) {
                currentIndex = -1
                currentPosition = 0L
            }
        }

        override fun addItems(index: Int, items: List<MediaItemData>) {
            addedCalls += index to items.toList()
            this.items.addAll(index, items)
            if (currentIndex >= index) currentIndex += items.size
        }

        override fun removeAt(index: Int) {
            removedIndices += index
            items.removeAt(index)
            if (currentIndex == index) {
                currentIndex = if (items.isEmpty()) -1 else index.coerceAtMost(items.lastIndex)
            } else if (currentIndex > index) {
                currentIndex--
            }
        }

        override fun move(fromIndex: Int, toIndex: Int) {
            moves += fromIndex to toIndex
            val moved = items.removeAt(fromIndex)
            items.add(toIndex, moved)
            when (currentIndex) {
                fromIndex -> currentIndex = toIndex
                in (fromIndex + 1)..toIndex -> currentIndex--
                in toIndex..<fromIndex -> currentIndex++
            }
        }

        override fun replaceAt(index: Int, item: MediaItemData) {
            replaced += index to item
            items[index] = item
        }

        override fun seekTo(index: Int, positionMs: Long) {
            seekCalls += index to positionMs
            currentIndex = index
            currentPosition = positionMs
        }

        override fun seekToDefaultPosition(index: Int) {
            defaultSeekCalls += index
            currentIndex = index
            currentPosition = 0L
        }

        override fun play() {
            playCalls++
            playWhenReady = true
        }
    }

    private class FakePlaybackHost : PlaybackHost {
        var resetCalls = 0
        var clearPendingDropsCalls = 0
        var persistCalls = 0

        override fun resetErrorRun() {
            resetCalls++
        }

        override fun dropProgressForSession(keys: Set<String>) = Unit

        override fun clearPendingDropsForSession() {
            clearPendingDropsCalls++
        }

        override fun persistProgressNow() {
            persistCalls++
        }

        override fun clearProgressForReset() = Unit

        override fun prepareForLibraryReset() = Unit
    }

    private class FakeQueueEnvironment(initial: List<MediaItemData>) : QueueEnvironment {
        var items: List<MediaItemData> = initial
        var loaded = true
        val progress = mutableMapOf<String, Long>()
        var lastUri: String? = null

        override fun playlist(): List<MediaItemData> = items

        override fun isPlaylistLoaded(): Boolean = loaded

        override fun progressOf(uri: String): Long? = progress[uri]

        override fun lastPlayedUri(): String? = lastUri
    }

    private class FakeQueueState : QueueState {
        override var pendingPlayUri: String? = null
    }

    private class Env(
        playlist: List<MediaItemData>,
        queue: FakeQueue,
    ) {
        val environment = FakeQueueEnvironment(playlist)
        val state = FakeQueueState()
        val host = FakePlaybackHost()
        val playback = PlaybackCoordinator().also { it.attach(host) }
        var queueOrNull: FakeQueue? = queue
        var stateSyncCount = 0
        val binder = QueueBinder(
            environment = environment,
            state = state,
            playback = playback,
            commands = { queueOrNull },
            onStateSynced = { stateSyncCount++ },
        )
    }

    private fun item(id: String, name: String = "$id.mp4", duration: Long = 100_000L) =
        MediaItemData(FakeUri("content://media/$id"), name, duration)

    @Test
    fun `matching queue needs no rebuild and clears pending drops`() {
        val a = item("a")
        val b = item("b")
        val queue = FakeQueue(listOf(a, b), initialIndex = 0)
        val env = Env(listOf(a, b), queue)

        env.binder.rebuildQueueAndClearPending(queue)

        assertTrue(queue.setCalls.isEmpty())
        assertTrue(queue.addedCalls.isEmpty())
        assertTrue(queue.removedIndices.isEmpty())
        assertTrue(queue.moves.isEmpty())
        assertTrue(queue.replaced.isEmpty())
        assertEquals(1, env.host.clearPendingDropsCalls)
    }

    @Test
    fun `inserting item applies diff edits without full reset`() {
        val a = item("a")
        val b = item("b")
        val c = item("c")
        val queue = FakeQueue(listOf(a, c), initialIndex = 0)
        val env = Env(listOf(a, b, c), queue)

        env.binder.rebuildQueueIfNeeded(queue)

        assertTrue(queue.setCalls.isEmpty())
        assertEquals(listOf(1 to listOf(b)), queue.addedCalls)
        assertEquals(listOf(a, b, c), queue.items)
        assertEquals(0, queue.currentIndex)
    }

    @Test
    fun `incremental update keeps the current item and its live position`() {
        val a = item("a")
        val b = item("b")
        val c = item("c")
        val queue = FakeQueue(listOf(a, b), initialIndex = 1, initialPosition = 42_000L)
        val env = Env(listOf(a, b), queue)
        env.environment.items = listOf(a, c, b)

        env.binder.rebuildQueueIfNeeded(queue)

        assertTrue(queue.setCalls.isEmpty())
        assertEquals(listOf(1 to listOf(c)), queue.addedCalls)
        assertEquals(2, queue.currentIndex)
        assertEquals("content://media/b", queue.currentUri)
        assertEquals(42_000L, queue.currentPosition)
        assertEquals(0, env.host.persistCalls)
    }

    @Test
    fun `removing the current item rebuilds from the following successor`() {
        val a = item("a")
        val b = item("b")
        val c = item("c")
        val d = item("d")
        val queue = FakeQueue(listOf(a, b, c, d), initialIndex = 1, initialPosition = 9_000L)
        val env = Env(listOf(a, c, d), queue)

        env.binder.rebuildQueueIfNeeded(queue)

        assertEquals(1, queue.setCalls.size)
        val call = queue.setCalls.single()
        assertEquals(listOf(a, c, d), call.items)
        assertEquals(1, call.startIndex)
        assertNull(call.positionMs)
        assertEquals(0, env.host.persistCalls)
    }

    @Test
    fun `title change replaces only the mismatched queue entry`() {
        val a = item("a", name = "old.mp4")
        val b = item("b")
        val renamed = item("a", name = "new.mp4")
        val queue = FakeQueue(listOf(a, b), initialIndex = 0)
        val env = Env(listOf(renamed, b), queue)

        env.binder.rebuildQueueIfNeeded(queue)

        assertTrue(queue.setCalls.isEmpty())
        assertEquals(listOf(0 to renamed), queue.replaced)
        assertEquals(listOf("new.mp4", "b.mp4"), queue.items.map { it.name })
    }

    @Test
    fun `selecting a different item resumes from saved progress and plays`() {
        val a = item("a")
        val b = item("b")
        val queue = FakeQueue(listOf(a, b), initialIndex = 1, initialPosition = 5_000L)
        val env = Env(listOf(a, b), queue)
        env.environment.progress[a.uri.toString()] = 30_000L

        env.binder.playSelectedMedia(a.uri.toString())

        assertEquals(listOf(0 to 30_000L), queue.seekCalls)
        assertEquals(1, queue.playCalls)
        assertEquals(1, env.host.resetCalls)
        assertEquals(1, env.host.persistCalls)
        assertNull(env.state.pendingPlayUri)
    }

    @Test
    fun `selecting the playing item keeps its live position`() {
        val a = item("a")
        val b = item("b")
        val queue = FakeQueue(listOf(a, b), initialIndex = 0, initialPosition = 30_000L)
        val env = Env(listOf(a, b), queue)
        env.environment.progress[a.uri.toString()] = 10_000L

        env.binder.playSelectedMedia(a.uri.toString())

        assertTrue(queue.seekCalls.isEmpty())
        assertTrue(queue.defaultSeekCalls.isEmpty())
        assertEquals(1, queue.playCalls)
    }

    @Test
    fun `selected play before controller is ready is replayed after pending selection`() {
        val a = item("a")
        val b = item("b")
        val queue = FakeQueue(listOf(a, b), initialIndex = 0)
        val env = Env(listOf(a, b), queue)
        env.queueOrNull = null

        env.binder.playSelectedMedia(b.uri.toString())
        assertEquals(b.uri.toString(), env.state.pendingPlayUri)

        env.queueOrNull = queue
        env.binder.playPendingSelection()

        assertNull(env.state.pendingPlayUri)
        assertEquals(listOf(1), queue.defaultSeekCalls)
        assertEquals(1, queue.playCalls)
    }

    @Test
    fun `restoring last played seeks to it and syncs adapter state`() {
        val a = item("a")
        val b = item("b")
        val queue = FakeQueue(listOf(a, b), initialIndex = 0, initialPosition = 0L)
        val env = Env(listOf(a, b), queue)
        env.environment.lastUri = b.uri.toString()
        env.environment.progress[b.uri.toString()] = 50_000L

        env.binder.restoreLastPlayed()

        assertEquals(listOf(1 to 50_000L), queue.seekCalls)
        assertEquals(1, env.stateSyncCount)
    }

    @Test
    fun `restoring last played never rewinds live background playback`() {
        val a = item("a")
        val b = item("b")
        val queue = FakeQueue(listOf(a, b), initialIndex = 1, initialPosition = 30_000L)
        val env = Env(listOf(a, b), queue)
        env.environment.lastUri = b.uri.toString()
        env.environment.progress[b.uri.toString()] = 10_000L

        env.binder.restoreLastPlayed()

        assertTrue(queue.seekCalls.isEmpty())
        assertEquals(1, env.stateSyncCount)
    }

    @Test
    fun `pending selection prevents restore from stealing the target`() {
        val a = item("a")
        val b = item("b")
        val queue = FakeQueue(listOf(a, b), initialIndex = 0)
        val env = Env(listOf(a, b), queue)
        env.environment.lastUri = b.uri.toString()
        env.state.pendingPlayUri = b.uri.toString()

        env.binder.restoreLastPlayed()

        assertTrue(queue.seekCalls.isEmpty())
        assertEquals(0, env.stateSyncCount)
    }
}

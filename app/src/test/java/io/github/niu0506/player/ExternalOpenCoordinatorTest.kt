package io.github.niu0506.player

import android.net.FakeUri
import android.net.Uri
import io.github.niu0506.player.data.indexOfMediaUri
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.ui.common.HintHandle
import io.github.niu0506.player.ui.external.ExternalOpenCoordinator
import io.github.niu0506.player.ui.external.ExternalOpenHost
import io.github.niu0506.player.ui.external.ExternalOpenPlatform
import io.github.niu0506.player.ui.external.ExternalOpenState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 外部打开编排：导入、就绪闸门、取消旧任务与消费清理。 */
class ExternalOpenCoordinatorTest {

    private class FakeExternalOpenState(
        override var pendingOpenUri: Uri? = null,
        override var pendingOpenName: String? = null,
    ) : ExternalOpenState

    private class FakeExternalOpenPlatform : ExternalOpenPlatform {
        var onResolve: suspend (Uri) -> String? = { "clip.mp4" }
        var onCanUseOriginal: suspend (Uri, Int) -> Boolean = { _, _ -> true }
        var onCopy: suspend (Uri, String) -> Uri? = { _, _ -> FakeUri("file:///copy/clip.mp4") }
        val resolved = mutableListOf<Uri>()
        val flagValues = mutableListOf<Int>()
        val copied = mutableListOf<Uri>()

        override suspend fun resolveDisplayName(uri: Uri): String? {
            resolved += uri
            return onResolve(uri)?.takeIf { it.isNotBlank() }
        }

        override suspend fun canUseOriginal(uri: Uri, flags: Int): Boolean {
            flagValues += flags
            return onCanUseOriginal(uri, flags)
        }

        override suspend fun copyToAppStorage(uri: Uri, displayName: String): Uri? {
            copied += uri
            return onCopy(uri, displayName)
        }
    }

    private class FakeExternalOpenHost : ExternalOpenHost {
        val items = mutableListOf<MediaItemData>()
        val added = mutableListOf<MediaItemData>()
        val renders = mutableListOf<List<MediaItemData>>()
        val playedIndices = mutableListOf<Int>()
        var importingHints = 0
        var dismissedHints = 0
        var copyFailedSnacks = 0
        var rebuildQueueCalls = 0
        var clearPendingPlayUriCalls = 0
        var clearConsumedIntentCalls = 0

        override fun showImportingHint(): HintHandle? {
            importingHints++
            return HintHandle().apply {
                dismisser = { dismissedHints++ }
            }
        }

        override fun snackCopyFailed() {
            copyFailedSnacks++
        }

        override fun unknownName(): String = "未知文件"

        override fun indexOf(uri: String): Int = indexOfMediaUri(items, uri)

        override fun addPlaylistItem(item: MediaItemData): List<MediaItemData> {
            added += item
            items += item
            return items.toList()
        }

        override fun renderPlaylist(list: List<MediaItemData>) {
            renders += list
        }

        override fun rebuildQueue() {
            rebuildQueueCalls++
        }

        override fun playAt(index: Int) {
            playedIndices += index
        }

        override fun clearPendingPlayUri() {
            clearPendingPlayUriCalls++
        }

        override fun clearConsumedIntent() {
            clearConsumedIntentCalls++
        }
    }

    private class Env {
        val state = FakeExternalOpenState()
        val platform = FakeExternalOpenPlatform()
        val host = FakeExternalOpenHost()
        val coordinator = ExternalOpenCoordinator(
            scope = CoroutineScope(Dispatchers.Unconfined),
            state = state,
            platform = platform,
            host = host,
            io = Dispatchers.Unconfined,
        )
    }

    @Test
    fun `intent before readiness is played once controller and playlist are ready`() {
        val env = Env()
        val uri = FakeUri("content://external/1")

        env.coordinator.onIntent(uri, 0)
        env.coordinator.onControllerReady()

        assertEquals(uri, env.state.pendingOpenUri)
        assertEquals("clip.mp4", env.state.pendingOpenName)
        assertTrue(env.host.playedIndices.isEmpty())

        env.coordinator.onPlaylistLoaded()

        assertEquals(listOf(0), env.host.playedIndices)
        assertNull(env.state.pendingOpenUri)
        assertNull(env.state.pendingOpenName)
        assertEquals(1, env.host.importingHints)
        assertEquals(1, env.host.dismissedHints)
    }

    @Test
    fun `intent arriving after readiness is played immediately`() {
        val env = Env()
        env.coordinator.onPlaylistLoaded()
        env.coordinator.onControllerReady()

        val uri = FakeUri("content://external/2")
        env.coordinator.onIntent(uri, 0)

        assertEquals(listOf(0), env.host.playedIndices)
        assertEquals(uri, env.host.items.single().uri)
        assertNull(env.state.pendingOpenUri)
    }

    @Test
    fun `a new intent cancels the in-flight import of the previous one`() {
        val env = Env()
        val first = FakeUri("content://external/first")
        val second = FakeUri("content://external/second")
        val copyStarted = CompletableDeferred<Unit>()
        env.platform.onCanUseOriginal = { uri, _ -> uri == second }
        env.platform.onCopy = { _, _ ->
            copyStarted.complete(Unit)
            CompletableDeferred<Uri?>().await()
        }
        env.coordinator.onControllerReady()
        env.coordinator.onPlaylistLoaded()

        env.coordinator.onIntent(first, 0)
        assertTrue(copyStarted.isCompleted)
        env.coordinator.onIntent(second, 0)

        assertEquals(listOf(first), env.platform.copied)
        assertEquals(listOf(second), env.host.items.map { it.uri })
        assertEquals(listOf(0), env.host.playedIndices)
        assertNull(env.state.pendingOpenUri)
        assertEquals(0, env.host.copyFailedSnacks)
    }

    @Test
    fun `directly readable uri is kept without copying`() {
        val env = Env()
        val uri = FakeUri("content://media/external/video/1")
        env.coordinator.onControllerReady()
        env.coordinator.onPlaylistLoaded()

        env.coordinator.onIntent(uri, 1)

        assertEquals(listOf(1), env.platform.flagValues)
        assertTrue(env.platform.copied.isEmpty())
        assertEquals(uri, env.host.items.single().uri)
        assertEquals(listOf(0), env.host.playedIndices)
    }

    @Test
    fun `copy failure reports an error and leaves nothing pending`() {
        val env = Env()
        env.platform.onCanUseOriginal = { _, _ -> false }
        env.platform.onCopy = { _, _ -> null }
        env.coordinator.onControllerReady()
        env.coordinator.onPlaylistLoaded()

        env.coordinator.onIntent(FakeUri("content://external/unreadable"), 0)

        assertEquals(1, env.host.copyFailedSnacks)
        assertTrue(env.host.items.isEmpty())
        assertTrue(env.host.playedIndices.isEmpty())
        assertNull(env.state.pendingOpenUri)
        assertNull(env.state.pendingOpenName)
        assertEquals(1, env.host.importingHints)
        assertEquals(1, env.host.dismissedHints)
    }

    @Test
    fun `consuming a pending external file adds, renders, queues, plays and clears markers`() {
        val env = Env()
        val uri = FakeUri("content://external/3")
        env.state.pendingOpenUri = uri
        env.state.pendingOpenName = "clip.mp4"
        env.coordinator.onPlaylistLoaded()

        env.coordinator.onControllerReady()

        assertEquals(1, env.host.added.size)
        assertEquals("clip.mp4", env.host.added.single().name)
        assertEquals(1, env.host.renders.size)
        assertEquals(1, env.host.rebuildQueueCalls)
        assertEquals(listOf(0), env.host.playedIndices)
        assertEquals(1, env.host.clearPendingPlayUriCalls)
        assertEquals(1, env.host.clearConsumedIntentCalls)
        assertNull(env.state.pendingOpenUri)
        assertNull(env.state.pendingOpenName)
    }

    @Test
    fun `stopping abandons a pending open so returning does not replay it`() {
        val env = Env()
        env.coordinator.onIntent(FakeUri("content://external/4"), 0)

        env.coordinator.onStopped()
        env.coordinator.onPlaylistLoaded()
        env.coordinator.onControllerReady()

        assertTrue(env.host.playedIndices.isEmpty())
        assertTrue(env.host.items.isEmpty())
        assertNull(env.state.pendingOpenUri)
        assertNull(env.state.pendingOpenName)
    }

    @Test
    fun `restored pending open plays only once across repeated readiness`() {
        val env = Env()
        env.state.pendingOpenUri = FakeUri("content://external/5")
        env.state.pendingOpenName = "clip.mp4"
        env.coordinator.onControllerReady()
        assertTrue(env.host.playedIndices.isEmpty())

        env.coordinator.onPlaylistLoaded()
        assertEquals(listOf(0), env.host.playedIndices)

        env.coordinator.onPlaylistLoaded()
        env.coordinator.onControllerReady()

        assertEquals(listOf(0), env.host.playedIndices)
        assertEquals(1, env.host.clearConsumedIntentCalls)
    }
}

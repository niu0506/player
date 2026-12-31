package io.github.niu0506.player

import android.content.Intent
import android.net.FakeUri
import android.net.Uri
import io.github.niu0506.player.ui.ExternalOpenCoordinator
import io.github.niu0506.player.ui.ExternalOpenHost
import io.github.niu0506.player.ui.ExternalOpenPlatform
import io.github.niu0506.player.ui.ExternalOpenState
import io.github.niu0506.player.ui.HintHandle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExternalMediaStoreTest {

    @Test
    fun `only persistable intent grants can be persisted`() {
        assertFalse(ExternalMediaStore.canPersist(0))
        assertFalse(ExternalMediaStore.canPersist(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        assertTrue(
            ExternalMediaStore.canPersist(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION,
            )
        )
    }

    @Test
    fun `media store uris are used directly only with matching partition permission`() {
        assertTrue(
            canUseOriginalMediaUri(
                "content://media/external/video/media/1",
                hasVideoAccess = true,
                hasAudioAccess = false,
            )
        )
        assertFalse(
            canUseOriginalMediaUri(
                "content://media/external/video/media/1",
                hasVideoAccess = false,
                hasAudioAccess = true,
            )
        )
        assertTrue(
            canUseOriginalMediaUri(
                "content://media/external_primary/audio/media/2",
                hasVideoAccess = false,
                hasAudioAccess = true,
            )
        )
        assertFalse(
            canUseOriginalMediaUri(
                "content://com.android.providers.downloads.documents/document/1",
                hasVideoAccess = true,
                hasAudioAccess = true,
            )
        )
    }
}

class MediaScanFilterTest {

    @Test
    fun `null display name uses fallback`() {
        assertEquals("未知文件", scanDisplayNameOrFallback(null, "未知文件"))
    }

    @Test
    fun `blank display name uses fallback`() {
        assertEquals("未知文件", scanDisplayNameOrFallback("  \t ", "未知文件"))
    }

    @Test
    fun `normal display name is kept`() {
        assertEquals("第 1 集.mp4", scanDisplayNameOrFallback("第 1 集.mp4", "未知文件"))
    }

    @Test
    fun `ringtone notification and alarm are excluded`() {
        assertTrue(isExcludedAudioType(1, 0, 0))
        assertTrue(isExcludedAudioType(0, 1, 0))
        assertTrue(isExcludedAudioType(0, 0, 1))
        assertFalse(isExcludedAudioType(0, 0, 0))
    }

    @Test
    fun `music rows are kept`() {
        assertFalse(isExcludedAudioRow(0, 0, 0, isMusic = 1, isRecording = 0))
    }

    @Test
    fun `non music rows are excluded`() {
        assertTrue(isExcludedAudioRow(0, 0, 0, isMusic = 0, isRecording = 0))
    }

    @Test
    fun `recording rows are excluded`() {
        assertTrue(isExcludedAudioRow(0, 0, 0, isMusic = 1, isRecording = 1))
    }

    @Test
    fun `ringtone rows are excluded even when marked as music`() {
        assertTrue(isExcludedAudioRow(1, 0, 0, isMusic = 1, isRecording = 0))
    }
}

class MediaStoreUriTest {

    @Test
    fun `media library uris are deletable`() {
        assertTrue(isMediaStoreMediaUri("content://media/external/video/media/42"))
        assertTrue(isMediaStoreMediaUri("content://media/external/audio/media/7?x=1"))
    }

    @Test
    fun `external provider uris are not deletable`() {
        assertFalse(isMediaStoreMediaUri("content://com.android.providers.downloads.documents/document/1"))
        assertFalse(isMediaStoreMediaUri("content://com.example.fileprovider/sdcard/movie.mp4"))
        assertFalse(isMediaStoreMediaUri("file:///sdcard/movie.mp4"))
    }
}

/** 媒体身份键归一化。 */
class MediaKeyTest {

    @Test
    fun `provider resource query identity is preserved while transient parameters are ignored`() {
        assertNotEquals(
            mediaKey("content://example.provider/video?id=100"),
            mediaKey("content://example.provider/video?id=200"),
        )
        assertEquals(
            mediaKey("content://example.provider/video?id=100&token=old"),
            mediaKey("content://example.provider/video?token=new&id=100"),
        )
    }

    @Test
    fun `query and trailing slash collapse to the same media key`() {
        assertEquals(
            mediaKey("content://media/video/1"),
            mediaKey("content://media/video/1/?token=abc"),
        )
        assertEquals("content://media/video/1", mediaKey("content://media/video/1?x=1").value)
    }

    @Test
    fun `external primary volume aliases the external volume`() {
        assertEquals(
            mediaKey("content://media/external/video/media/42"),
            mediaKey("content://media/external_primary/video/media/42?token=old"),
        )
    }
}

class ScannedMetadataMergeTest {

    @Test
    fun `existing item metadata is refreshed from scan`() {
        val items = listOf(item("content://video/1", "旧名.mp4", 10_000, "旧目录"))
        val scanned = listOf(item("content://video/1", "新名.mp4", 20_000, "新目录"))

        val result = mergeScannedMetadata(items, scanned)

        assertEquals("新名.mp4", result.single().name)
        assertEquals(20_000L, result.single().duration)
        assertEquals("新目录", result.single().folderKey)
    }

    @Test
    fun `blank name and zero duration keep existing values`() {
        val items = listOf(item("content://video/1", "旧名.mp4", 10_000, "目录"))
        val scanned = listOf(item("content://video/1", "  ", 0, "目录"))

        val result = mergeScannedMetadata(items, scanned)

        assertEquals("旧名.mp4", result.single().name)
        assertEquals(10_000L, result.single().duration)
    }

    @Test
    fun `moving to root clears the folder key`() {
        val items = listOf(item("content://video/1", "剧.mp4", 10_000, "Movies/剧A"))
        val scanned = listOf(item("content://video/1", "剧.mp4", 10_000, ""))

        assertEquals("", mergeScannedMetadata(items, scanned).single().folderKey)
    }

    @Test
    fun `items not present in scan keep their metadata`() {
        val items = listOf(item("content://video/9", "第9集.mp4", 10_000, "Movies/剧A"))
        val scanned = listOf(item("content://video/1", "第1集.mp4", 10_000, "Movies/剧A"))

        val result = mergeScannedMetadata(items, scanned)

        assertEquals(items, result)
        assertTrue(result === items)
    }

    @Test
    fun `empty scan returns the original list`() {
        val items = listOf(item("content://video/1", "第1集.mp4"))
        assertTrue(mergeScannedMetadata(items, emptyList()) === items)
    }

    @Test
    fun `uri set and size are preserved`() {
        val items = listOf(
            item("content://video/1", "第1集.mp4"),
            item("content://video/2", "第2集.mp4"),
        )
        val scanned = listOf(item("content://video/1", "第1集（重命名）.mp4", 10_000, "Movies"))
        val result = mergeScannedMetadata(items, scanned)

        assertEquals(items.size, result.size)
        assertEquals(
            items.map { it.uri.toString() }.toSet(),
            result.map { it.uri.toString() }.toSet(),
        )
    }
}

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
        val flagValues = mutableListOf<Int>()
        val copied = mutableListOf<Uri>()

        override suspend fun resolveDisplayName(uri: Uri): String? {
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

        override fun showImportingHint(): HintHandle {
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

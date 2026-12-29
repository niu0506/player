package io.github.niu0506.player

import android.net.FakeUri
import android.net.Uri
import android.os.Build
import androidx.annotation.StringRes
import io.github.niu0506.player.data.indexOfMediaUri
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.model.mediaKey
import io.github.niu0506.player.playback.PlaybackCoordinator
import io.github.niu0506.player.ui.common.HintHandle
import io.github.niu0506.player.ui.common.HintKind
import io.github.niu0506.player.ui.deletion.DeletePendingState
import io.github.niu0506.player.ui.deletion.DeletionCoordinator
import io.github.niu0506.player.ui.deletion.DeletionUi
import io.github.niu0506.player.ui.deletion.DirectDeleteOutcome
import io.github.niu0506.player.ui.deletion.FileDeletePlatform
import io.github.niu0506.player.ui.deletion.FileDeletionController
import io.github.niu0506.player.ui.deletion.ManagedCopyCleaner
import io.github.niu0506.player.ui.deletion.PlaylistEditor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers

/** SHA-256("abc") 的已知向量。 */
internal const val SHA256_ABC = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

/** 仅用于比较 URI 的列表条目。 */
internal fun item(uri: String): MediaItemData = MediaItemData(FakeUri(uri), uri)

/** 构造带元数据的列表条目。 */
internal fun item(uri: String, name: String, duration: Long = 0L, folder: String = "") =
    MediaItemData(FakeUri(uri), name, duration, folder)

/** Redesign 逻辑测试使用的媒体条目构造。 */
internal fun media(uri: String, name: String, duration: Long = 0L, folder: String = "") =
    MediaItemData(FakeUri(uri), name, duration, folder)

internal class FakePlaylistEditor(initial: List<MediaItemData>) : PlaylistEditor {
    var items: List<MediaItemData> = initial

    override fun getPlaylist(): List<MediaItemData> = items

    override fun removeItem(uri: Uri): List<MediaItemData> {
        items = items.filterNot { mediaKey(it.uri) == mediaKey(uri) }
        return items
    }

    override fun removeItems(uris: Collection<String>): List<MediaItemData> {
        val keys = uris.mapTo(HashSet()) { mediaKey(it) }
        items = items.filterNot { mediaKey(it.uri) in keys }
        return items
    }

    override fun restoreItem(item: MediaItemData, index: Int): List<MediaItemData> {
        if (indexOfMediaUri(items, item.uri.toString()) >= 0) return items
        val restored = items.toMutableList()
        restored.add(index.coerceIn(0, restored.size), item)
        items = restored
        return items
    }
}

internal class FakeDeletePendingState : DeletePendingState {
    override var pendingFileDeleteUri: Uri? = null

    override var pendingBatchDeleteUris: List<Uri>? = null

    override var pendingBatchDeleteRemainderUris: List<Uri>? = null
}

internal class FakeFileDeletePlatform(
    override val sdkInt: Int,
    var legacyPermission: Boolean = false,
) : FileDeletePlatform {
    val systemDeleteRequests = mutableListOf<List<Uri>>()
    var systemDeleteAccepted = true
    val consentTokens = mutableListOf<Any>()
    var writePermissionRequests = 0
    var directDeleteCalls = 0
    var directDelete: (Uri, Boolean) -> DirectDeleteOutcome = { _, _ -> DirectDeleteOutcome.Deleted }

    override fun hasLegacyWritePermission(): Boolean = legacyPermission

    override fun requestSystemDelete(uris: List<Uri>): Boolean {
        systemDeleteRequests += uris
        return systemDeleteAccepted
    }

    override fun launchConsent(token: Any) {
        consentTokens += token
    }

    override fun requestWritePermission() {
        writePermissionRequests++
    }

    override fun deleteDirectly(uri: Uri, allowConsent: Boolean): DirectDeleteOutcome {
        directDeleteCalls++
        return directDelete(uri, allowConsent)
    }
}

internal data class UndoHintCall(
    val messageRes: Int,
    val arg: Int?,
    val onAction: () -> Unit,
    val onDismissed: () -> Unit,
)

internal data class SnackCall(
    val messageRes: Int,
    val arg: Int?,
    val kind: HintKind,
    val long: Boolean,
)

internal data class BatchConfirmCall(
    val selectedCount: Int,
    val storeCount: Int,
    val externalCount: Int,
)

internal class FakeDeletionUi : DeletionUi {
    val renders = mutableListOf<List<MediaItemData>>()
    val snacks = mutableListOf<SnackCall>()
    val undoHints = mutableListOf<UndoHintCall>()
    val removeFromQueueCalls = mutableListOf<Uri>()
    val batchConfirms = mutableListOf<BatchConfirmCall>()
    var rebuildQueueCalls = 0
    var rebuildQueueAndClearPendingCalls = 0
    var syncPlaybackUiCalls = 0
    var syncAdapterCalls = 0
    var exitSelectionCalls = 0
    var deleteConfirmItem: MediaItemData? = null
    var deleteConfirmAction: (() -> Unit)? = null
    var batchConfirmAction: (() -> Unit)? = null

    override fun syncAdapterPlayingState() {
        syncAdapterCalls++
    }

    override fun renderPlaylist(list: List<MediaItemData>) {
        renders += list
    }

    override fun rebuildQueue() {
        rebuildQueueCalls++
    }

    override fun rebuildQueueAndClearPending() {
        rebuildQueueAndClearPendingCalls++
    }

    override fun syncPlaybackUi() {
        syncPlaybackUiCalls++
    }

    override fun removeFromQueue(uri: Uri) {
        removeFromQueueCalls += uri
    }

    override fun showUndoHint(
        @StringRes messageRes: Int,
        arg: Int?,
        onAction: () -> Unit,
        onDismissed: () -> Unit,
    ): HintHandle? {
        undoHints += UndoHintCall(messageRes, arg, onAction, onDismissed)
        return HintHandle()
    }

    override fun snack(
        @StringRes messageRes: Int,
        arg: Int?,
        kind: HintKind,
        long: Boolean,
    ) {
        snacks += SnackCall(messageRes, arg, kind, long)
    }

    override fun showDeleteFileConfirm(item: MediaItemData, onConfirm: () -> Unit) {
        deleteConfirmItem = item
        deleteConfirmAction = onConfirm
    }

    override fun showBatchDeleteConfirm(
        selectedCount: Int,
        storeCount: Int,
        externalCount: Int,
        onConfirm: () -> Unit,
    ) {
        batchConfirms += BatchConfirmCall(selectedCount, storeCount, externalCount)
        batchConfirmAction = onConfirm
    }

    override fun exitSelection() {
        exitSelectionCalls++
    }
}

internal class DeletionTestEnv(
    items: List<MediaItemData>,
    sdkInt: Int = Build.VERSION_CODES.R,
    legacyPermission: Boolean = false,
) {
    val editor = FakePlaylistEditor(items)
    val pending = FakeDeletePendingState()
    val platform = FakeFileDeletePlatform(sdkInt, legacyPermission)
    val ui = FakeDeletionUi()
    val droppedProgress = mutableListOf<Set<String>>()
    val discardedUris = mutableListOf<List<Uri>>()
    val coordinator = DeletionCoordinator(
        editor = editor,
        playback = PlaybackCoordinator(deleteProgress = { droppedProgress += it }),
        ui = ui,
        cleaner = ManagedCopyCleaner { uris, _ -> discardedUris += uris },
        fileDeletionFactory = { callbacks ->
            FileDeletionController(
                pending = pending,
                platform = platform,
                ui = ui,
                callbacks = callbacks,
                scope = CoroutineScope(Dispatchers.Unconfined),
                io = Dispatchers.Unconfined,
            )
        },
    )
}

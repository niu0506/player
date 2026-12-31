package io.github.niu0506.player.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.StringRes
import io.github.niu0506.player.MediaItemData
import io.github.niu0506.player.PendingDeletion
import io.github.niu0506.player.PlaybackCoordinator
import io.github.niu0506.player.R
import io.github.niu0506.player.indexOfMediaUri
import io.github.niu0506.player.isMediaStoreMediaUri
import io.github.niu0506.player.mediaKey
import io.github.niu0506.player.shouldCommitPendingDeletion

// 删除条目与撤销窗口的编排，以及删除流程的窄接口与 Android 平台实现。

/**
 * 删除与撤销的界面级协调器。
 *
 * 列表写操作经 [PlaylistEditor] 完成，文件删除交给 [FileDeletionController]，
 * 界面副作用收拢在 [DeletionUi]，因此整条删除/撤销链路可以在纯 JVM 单测里覆盖。
 */
internal class DeletionCoordinator(
    private val editor: PlaylistEditor,
    private val playback: PlaybackCoordinator,
    private val ui: DeletionUi,
    private val cleaner: ManagedCopyCleaner,
    fileDeletionFactory: (FileDeleteCallbacks) -> FileDeletionController,
) : FileDeleteCallbacks {
    internal val fileDeletion: FileDeletionController by lazy { fileDeletionFactory(this) }
    private var pendingDeletion: PendingDeletion? = null
    private var deleteHint: HintHandle? = null
    private var pendingBatchRemoval: PendingBatchRemoval? = null
    private var batchDeleteHint: HintHandle? = null

    private data class PendingBatchRemoval(val entries: List<Pair<MediaItemData, Int>>)

    /** 单个条目删除入口：外部来源立即移除并可撤销；媒体库文件直接走系统删除确认。 */
    fun requestDeleteItem(uri: String) {
        val list = editor.getPlaylist()
        val index = indexOfMediaUri(list, uri)
        val item = list.getOrNull(index) ?: return
        if (!isMediaStoreMediaUri(uri)) {
            removeItemFromPlaylist(index)
            return
        }
        // 系统删除确认是唯一一次确认，应用内不再重复弹窗。
        fileDeletion.deleteFile(item.uri)
    }

    /** 多选删除入口：先确定设备文件与外部条目，再按类型分别处理。 */
    fun deleteSelectedItems(selectedKeys: Collection<String>) {
        if (selectedKeys.isEmpty()) return
        val current = editor.getPlaylist()
        val selected = current.withIndex().filter { selectedKeys.contains(mediaKey(it.value.uri).value) }
        if (selected.isEmpty()) {
            ui.exitSelection()
            return
        }
        val storeItems = selected.filter { isMediaStoreMediaUri(it.value.uri.toString()) }
        val externalItems = selected.filterNot { isMediaStoreMediaUri(it.value.uri.toString()) }
        ui.showBatchDeleteConfirm(
            selectedCount = selected.size,
            storeCount = storeItems.size,
            externalCount = externalItems.size,
        ) {
            val storeUris = storeItems.map { it.value.uri }
            val externals = externalItems.map { it.value }
            ui.exitSelection()
            if (externals.isNotEmpty()) removeExternalBatch(externals)
            if (storeUris.isNotEmpty()) fileDeletion.deleteFiles(storeUris)
        }
    }

    private fun undoDelete() {
        val pending = pendingDeletion ?: return
        pendingDeletion = null
        // 撤销窗口内扫描可能已把该文件加回；仓库的恢复逻辑本身幂等，这里只避免重复渲染。
        val before = editor.getPlaylist()
        val updated = editor.restoreItem(pending.item, pending.index)
        if (updated !== before) {
            ui.renderPlaylist(updated)
            ui.rebuildQueue()
        }
    }

    /**
     * 结算一笔待提交的删除。
     *
     * [dismissed] 必须是触发这次回调的那一笔：提示的关闭回调可能晚于下一笔删除执行，
     * 靠身份校验避免把新那笔提前结算（那会让它的「撤销」静默失效）。
     */
    private fun commitPendingDeletion(dismissed: PendingDeletion) {
        if (!shouldCommitPendingDeletion(pendingDeletion, dismissed)) return
        pendingDeletion = null
        playback.dropProgress(dismissed.item.uri.toString())
        cleaner.discard(listOf(dismissed.item.uri), editor.getPlaylist().map { it.uri.toString() })
    }

    private fun removeExternalBatch(items: List<MediaItemData>) {
        val current = editor.getPlaylist()
        val indexed = items.mapNotNull { item ->
            val idx = indexOfMediaUri(current, item.uri.toString())
            if (idx >= 0) item to idx else null
        }.sortedBy { it.second }
        if (indexed.isEmpty()) return
        settlePending()
        val updated = editor.removeItems(indexed.map { it.first.uri.toString() })
        ui.renderPlaylist(updated)
        ui.rebuildQueueAndClearPending()
        val pending = PendingBatchRemoval(indexed)
        pendingBatchRemoval = pending
        batchDeleteHint = ui.showUndoHint(
            messageRes = R.string.selection_removed_external,
            arg = indexed.size,
            onAction = {
                if (pendingBatchRemoval === pending) {
                    pendingBatchRemoval = null
                    var restored = editor.getPlaylist()
                    for ([item, index] in pending.entries.sortedBy { it.second }) {
                        restored = editor.restoreItem(item, index)
                    }
                    ui.renderPlaylist(restored)
                    ui.rebuildQueue()
                    ui.syncPlaybackUi()
                }
            },
            onDismissed = { commitPendingBatchRemoval(pending) },
        )
    }

    private fun commitPendingBatchRemoval(pending: PendingBatchRemoval) {
        if (pendingBatchRemoval !== pending) return
        pendingBatchRemoval = null
        batchDeleteHint = null
        playback.dropProgress(pending.entries.map { it.first.uri.toString() })
        cleaner.discard(pending.entries.map { it.first.uri }, editor.getPlaylist().map { it.uri.toString() })
    }

    /**
     * 删除条目，并从播放列表与队列中移除。
     *
     * [undoable] 为 false 时表示文件已被真正删除：立即清理进度，不再提供撤销。
     */
    private fun removeItemFromPlaylist(index: Int, undoable: Boolean = true) {
        val current = editor.getPlaylist()
        if (index !in current.indices) return
        // 上一笔删除先落定，避免撤销窗口叠加
        settlePending()
        val item = current[index]
        ui.removeFromQueue(item.uri)
        val updated = editor.removeItem(item.uri)
        ui.syncAdapterPlayingState()
        ui.renderPlaylist(updated)
        if (!undoable) {
            // 文件已删除，撤销无法恢复，直接清理进度
            deleteHint = null
            pendingDeletion = null
            playback.dropProgress(item.uri.toString())
            ui.snack(R.string.toast_deleted, kind = HintKind.SUCCESS)
            return
        }
        // 进度延后清理：撤销窗口内仍可恢复，窗口结束才真正删除。
        // 关闭回调必须捕获「这一笔」而不是捕获方法：提示收起有退出动画，上一条的
        // 回调会晚于新一笔入队才执行，捕获方法就会拿它去结算新那笔。
        val pending = PendingDeletion(item, index)
        pendingDeletion = pending
        deleteHint = ui.showUndoHint(
            messageRes = R.string.toast_deleted,
            arg = null,
            onAction = { undoDelete() },
            onDismissed = { commitPendingDeletion(pending) },
        )
    }

    override fun onFileDeleted(uri: Uri) {
        val index = indexOfMediaUri(editor.getPlaylist(), uri.toString())
        if (index >= 0) {
            removeItemFromPlaylist(index, undoable = false)
        } else {
            playback.dropProgress(uri.toString())
            ui.snack(R.string.toast_deleted, kind = HintKind.SUCCESS)
        }
        cleaner.discard(listOf(uri), editor.getPlaylist().map { it.uri.toString() })
    }

    override fun onBatchFilesDeleted(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val strings = uris.map { it.toString() }
        playback.dropProgress(strings)
        val updated = editor.removeItems(strings)
        ui.renderPlaylist(updated)
        ui.rebuildQueueAndClearPending()
        cleaner.discard(uris, editor.getPlaylist().map { it.uri.toString() })
        ui.snack(R.string.selection_deleted, arg = uris.size, kind = HintKind.SUCCESS)
    }

    /** 退到后台时把未结算的撤销落定，避免退出后进度/副本悬空。 */
    fun settlePending() {
        deleteHint?.dismiss()
        pendingDeletion?.let(::commitPendingDeletion)
        batchDeleteHint?.dismiss()
        pendingBatchRemoval?.let(::commitPendingBatchRemoval)
    }

    /** 重置本地数据：终止排队中的文件删除并作废全部待撤销项。 */
    fun reset() {
        fileDeletion.reset()
        deleteHint?.dismiss()
        pendingDeletion = null
        batchDeleteHint?.dismiss()
        pendingBatchRemoval = null
    }
}

// 删除流程的窄接口：由 MainActivity / MainViewModel / Android 平台适配实现，测试全部替换为假实现。

/** 播放列表的原子编辑端口；由 PlayerRepository 适配实现。 */
internal interface PlaylistEditor {
    fun getPlaylist(): List<MediaItemData>

    fun removeItem(uri: Uri): List<MediaItemData>

    fun removeItems(uris: Collection<String>): List<MediaItemData>

    fun restoreItem(item: MediaItemData, index: Int): List<MediaItemData>
}

/** 系统删除确认期间跨 Activity 重建保留的状态；由 MainViewModel 实现。 */
internal interface DeletePendingState {
    var pendingFileDeleteUri: Uri?
    var pendingBatchDeleteUris: List<Uri>?
    var pendingBatchDeleteRemainderUris: List<Uri>?
}

/** 文件删除的平台入口：发起系统删除确认，便于纯 JVM 测试替换。 */
internal interface FileDeletePlatform {
    /** 发起系统删除确认，失败返回 false。 */
    fun requestSystemDelete(uris: List<Uri>): Boolean
}

/** 文件删除完成后的回调；由 DeletionCoordinator 实现。 */
internal interface FileDeleteCallbacks {
    fun onFileDeleted(uri: Uri)

    fun onBatchFilesDeleted(uris: List<Uri>)
}

/** 撤销窗口结束后回收应用私有副本与持久授权的端口。 */
internal fun interface ManagedCopyCleaner {
    fun discard(uris: List<Uri>, referencedUris: List<String>)
}

/** 删除流程的界面端口；测试用假实现记录调用序列。 */
internal interface DeletionUi {
    fun syncAdapterPlayingState()

    fun renderPlaylist(list: List<MediaItemData>)

    fun rebuildQueue()

    fun rebuildQueueAndClearPending()

    fun syncPlaybackUi()

    fun removeFromQueue(uri: Uri)

    fun showUndoHint(
        @StringRes messageRes: Int,
        arg: Int?,
        onAction: () -> Unit,
        onDismissed: () -> Unit,
    ): HintHandle?

    fun snack(
        @StringRes messageRes: Int,
        arg: Int? = null,
        kind: HintKind = HintKind.INFO,
        long: Boolean = false,
    )

    fun showBatchDeleteConfirm(
        selectedCount: Int,
        storeCount: Int,
        externalCount: Int,
        onConfirm: () -> Unit,
    )

    fun exitSelection()
}

// Android 平台的文件删除实现：发起系统删除确认。
internal class AndroidFileDeletePlatform(
    private val context: Context,
    private val launchIntentSender: (IntentSender) -> Unit,
) : FileDeletePlatform {

    @SuppressLint("NewApi", "ObsoleteSdkInt")
    override fun requestSystemDelete(uris: List<Uri>): Boolean {
        if (uris.isEmpty()) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        return runCatching {
            launchIntentSender(MediaStore.createDeleteRequest(context.contentResolver, uris).intentSender)
            true
        }.getOrElse { error ->
            Log.e(TAG, "无法发起系统删除请求", error)
            false
        }
    }

    private companion object {
        const val TAG = "FileDeletePlatform"
    }
}

// 媒体文件删除的调度：发起系统删除确认并处理结果，批量按 200 分片。

/** 删除入口与系统删除确认回调的统一门面；Activity 只保留注册与转发。 */
internal class FileDeletionController(
    private val pending: DeletePendingState,
    private val platform: FileDeletePlatform,
    private val ui: DeletionUi,
    private val callbacks: FileDeleteCallbacks,
) {
    private companion object {
        /** MediaStore.createDeleteRequest 的单次请求上限，避免 Binder 请求过大。 */
        const val SYSTEM_DELETE_BATCH_SIZE = 200
    }

    fun deleteFile(uri: Uri) {
        pending.pendingFileDeleteUri = uri
        pending.pendingBatchDeleteUris = null
        if (!platform.requestSystemDelete(listOf(uri))) {
            pending.pendingFileDeleteUri = null
            ui.snack(R.string.delete_file_failed, kind = HintKind.ERROR, long = true)
        }
    }

    fun deleteFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        requestSystemDeleteBatch(uris)
    }

    /** 系统删除确认 launcher 回调：先按待处理状态区分批量与单条。 */
    fun onSystemDeleteResult(ok: Boolean) {
        val pendingBatch = pending.pendingBatchDeleteUris
        val pendingUri = pending.pendingFileDeleteUri
        pending.pendingFileDeleteUri = null
        pending.pendingBatchDeleteUris = null
        if (pendingBatch != null) {
            handleBatchResult(pendingBatch, ok)
        } else if (pendingUri != null) {
            handleSingleResult(pendingUri, ok)
        }
    }

    /** 重置本地数据：清掉待处理的删除状态。 */
    fun reset() {
        pending.pendingFileDeleteUri = null
        pending.pendingBatchDeleteUris = null
        pending.pendingBatchDeleteRemainderUris = null
    }

    private fun handleSingleResult(uri: Uri, ok: Boolean) {
        if (!ok) {
            ui.snack(R.string.delete_file_cancelled)
            return
        }
        callbacks.onFileDeleted(uri)
    }

    private fun handleBatchResult(batch: List<Uri>, ok: Boolean) {
        if (!ok) {
            pending.pendingBatchDeleteRemainderUris = null
            ui.snack(R.string.delete_file_cancelled)
            return
        }
        callbacks.onBatchFilesDeleted(batch)
        val remainder = pending.pendingBatchDeleteRemainderUris ?: return
        pending.pendingBatchDeleteRemainderUris = null
        requestSystemDeleteBatch(remainder)
    }

    private fun requestSystemDeleteBatch(uris: List<Uri>) {
        val batch = uris.take(SYSTEM_DELETE_BATCH_SIZE)
        pending.pendingBatchDeleteUris = batch
        pending.pendingBatchDeleteRemainderUris = uris.drop(batch.size).ifEmpty { null }
        pending.pendingFileDeleteUri = null
        if (!platform.requestSystemDelete(batch)) {
            pending.pendingBatchDeleteUris = null
            pending.pendingBatchDeleteRemainderUris = null
            ui.snack(R.string.batch_delete_failed, kind = HintKind.ERROR, long = true)
        }
    }
}

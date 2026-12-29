// 媒体文件删除的调度：单个文件按系统版本分流，批量按 200 分片或逐项排队。
package io.github.niu0506.player.ui.deletion

import android.net.Uri
import android.os.Build
import io.github.niu0506.player.R
import io.github.niu0506.player.domain.DeleteStrategy
import io.github.niu0506.player.domain.resolveDeleteStrategy
import io.github.niu0506.player.ui.common.HintKind
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.ArrayDeque

/** 删除入口与两个 launcher 回调的统一门面；Activity 只保留注册与转发。 */
internal class FileDeletionController(
    private val pending: DeletePendingState,
    private val platform: FileDeletePlatform,
    ui: DeletionUi,
    callbacks: FileDeleteCallbacks,
    scope: CoroutineScope,
    io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val single = SingleFileDeletion(pending, platform, ui, callbacks, scope, io)
    private val batch = BatchFileDeletion(pending, platform, ui, callbacks) { uri, onFinished ->
        single.delete(uri, onFinished)
    }

    fun deleteFile(uri: Uri, onFinished: (() -> Unit)? = null) = single.delete(uri, onFinished)

    fun deleteFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (platform.sdkInt >= Build.VERSION_CODES.R) {
            pending.pendingBatchDeleteRemainderUris = null
            batch.requestSystemDeleteBatch(uris)
        } else {
            batch.enqueueLegacy(uris)
        }
    }

    /** 系统删除确认 launcher 回调：先按待处理状态区分批量与单条，再交给对应流程。 */
    fun onSystemDeleteResult(ok: Boolean) {
        val pendingBatch = pending.pendingBatchDeleteUris
        val pendingUri = pending.pendingFileDeleteUri
        pending.pendingFileDeleteUri = null
        pending.pendingBatchDeleteUris = null
        if (pendingBatch != null) {
            batch.onSystemDeleteResult(pendingBatch, ok)
        } else if (pendingUri != null) {
            single.onSystemDeleteResult(pendingUri, ok)
        }
    }

    /** 旧版写权限 launcher 回调；拒绝时先清空剩余排队项，避免下一项继续弹授权。 */
    fun onWritePermissionResult(granted: Boolean) {
        if (!granted) batch.clearQueue()
        single.onWritePermissionResult(granted)
    }

    fun reset() {
        batch.reset()
        single.reset()
        pending.pendingFileDeleteUri = null
        pending.pendingBatchDeleteUris = null
        pending.pendingBatchDeleteRemainderUris = null
    }
}

private class SingleFileDeletion(
    private val pending: DeletePendingState,
    private val platform: FileDeletePlatform,
    private val ui: DeletionUi,
    private val callbacks: FileDeleteCallbacks,
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
) {
    private var pendingCompletion: (() -> Unit)? = null

    fun delete(uri: Uri, onFinished: (() -> Unit)? = null) {
        pendingCompletion = onFinished
        when (resolveDeleteStrategy(platform.sdkInt, platform.hasLegacyWritePermission())) {
            DeleteStrategy.SYSTEM_DELETE_REQUEST -> {
                if (platform.sdkInt >= Build.VERSION_CODES.R) deleteWithSystemRequest(uri)
            }

            DeleteStrategy.DIRECT_DELETE_WITH_CONSENT -> {
                if (platform.sdkInt >= Build.VERSION_CODES.Q) deleteOnQ(uri, allowConsent = true)
            }

            DeleteStrategy.DIRECT_DELETE_LEGACY -> deleteFileOnLegacy(uri)

            DeleteStrategy.REQUEST_WRITE_PERMISSION -> {
                pending.pendingFileDeleteUri = uri
                platform.requestWritePermission()
            }
        }
    }

    fun onSystemDeleteResult(uri: Uri, ok: Boolean) {
        if (!ok) {
            ui.snack(R.string.delete_file_cancelled)
            finishAttempt()
            return
        }
        if (platform.sdkInt >= Build.VERSION_CODES.Q && platform.sdkInt < Build.VERSION_CODES.R) {
            deleteOnQ(uri, allowConsent = false)
        } else {
            callbacks.onFileDeleted(uri)
            finishAttempt()
        }
    }

    fun onWritePermissionResult(granted: Boolean) {
        val uri = pending.pendingFileDeleteUri
        pending.pendingFileDeleteUri = null
        when {
            !granted -> {
                ui.snack(R.string.delete_file_permission_denied, kind = HintKind.ERROR, long = true)
                finishAttempt()
            }

            uri != null -> deleteFileOnLegacy(uri)

            else -> finishAttempt()
        }
    }

    fun reset() {
        pendingCompletion = null
    }

    private fun deleteWithSystemRequest(uri: Uri) {
        pending.pendingFileDeleteUri = uri
        if (!platform.requestSystemDelete(listOf(uri))) {
            pending.pendingFileDeleteUri = null
            ui.snack(R.string.delete_file_failed, kind = HintKind.ERROR, long = true)
            finishAttempt()
        }
    }

    private fun deleteOnQ(uri: Uri, allowConsent: Boolean) {
        scope.launch {
            val outcome = withContext(io) { platform.deleteDirectly(uri, allowConsent) }
            when (outcome) {
                DirectDeleteOutcome.Deleted -> {
                    callbacks.onFileDeleted(uri)
                    finishAttempt()
                }

                is DirectDeleteOutcome.NeedsConsent -> {
                    pending.pendingFileDeleteUri = uri
                    platform.launchConsent(outcome.token)
                }

                DirectDeleteOutcome.Failed -> {
                    ui.snack(R.string.delete_file_failed, kind = HintKind.ERROR, long = true)
                    finishAttempt()
                }
            }
        }
    }

    private fun deleteFileOnLegacy(uri: Uri) {
        scope.launch {
            val outcome = withContext(io) { platform.deleteDirectly(uri, allowConsent = false) }
            if (outcome == DirectDeleteOutcome.Deleted) {
                callbacks.onFileDeleted(uri)
            } else {
                ui.snack(R.string.delete_file_failed, kind = HintKind.ERROR, long = true)
            }
            finishAttempt()
        }
    }

    private fun finishAttempt() {
        val callback = pendingCompletion
        pendingCompletion = null
        callback?.invoke()
    }
}

private class BatchFileDeletion(
    private val pending: DeletePendingState,
    private val platform: FileDeletePlatform,
    private val ui: DeletionUi,
    private val callbacks: FileDeleteCallbacks,
    private val deleteSingle: (Uri, (() -> Unit)?) -> Unit,
) {
    private companion object {
        /** MediaStore.createDeleteRequest 的单次请求上限，避免 Binder 请求过大。 */
        const val SYSTEM_DELETE_BATCH_SIZE = 200
    }

    private val queuedFileDeletes = ArrayDeque<Uri>()
    private var queuedFileDeleteRunning = false

    fun requestSystemDeleteBatch(uris: List<Uri>) {
        if (uris.isEmpty() || platform.sdkInt < Build.VERSION_CODES.R) return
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

    fun onSystemDeleteResult(batch: List<Uri>, ok: Boolean) {
        if (!ok) {
            pending.pendingBatchDeleteRemainderUris = null
            ui.snack(R.string.delete_file_cancelled)
            return
        }
        callbacks.onBatchFilesDeleted(batch)
        requestNextBatch()
    }

    fun enqueueLegacy(uris: List<Uri>) {
        queuedFileDeletes.addAll(uris)
        runNextQueued()
    }

    fun clearQueue() {
        queuedFileDeletes.clear()
    }

    fun reset() {
        queuedFileDeletes.clear()
        queuedFileDeleteRunning = false
    }

    private fun requestNextBatch() {
        val remainder = pending.pendingBatchDeleteRemainderUris ?: return
        pending.pendingBatchDeleteRemainderUris = null
        requestSystemDeleteBatch(remainder)
    }

    private fun runNextQueued() {
        if (queuedFileDeleteRunning) return
        val next = queuedFileDeletes.pollFirst() ?: return
        queuedFileDeleteRunning = true
        deleteSingle(next) {
            queuedFileDeleteRunning = false
            runNextQueued()
        }
    }
}

// 扫描、外部打开、删除与本地数据重置：MainActivity 的适配器与扩展。
@file:Suppress("TooManyFunctions")
package io.github.niu0506.player.ui

import android.content.Intent
import android.net.Uri
import android.view.View
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import io.github.niu0506.player.R
import io.github.niu0506.player.data.ExternalMediaStore
import io.github.niu0506.player.data.findMediaItemIndexByUri
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.ui.common.HintHandle
import io.github.niu0506.player.ui.common.HintKind
import io.github.niu0506.player.ui.common.ShapeBackgrounds
import io.github.niu0506.player.ui.common.showConfirmDialog
import io.github.niu0506.player.ui.common.showHint
import io.github.niu0506.player.ui.common.snackErrorLong
import io.github.niu0506.player.ui.common.snackMessage
import io.github.niu0506.player.ui.common.snackSuccess
import io.github.niu0506.player.ui.deletion.AndroidFileDeletePlatform
import io.github.niu0506.player.ui.deletion.DeletionCoordinator
import io.github.niu0506.player.ui.deletion.DeletionUi
import io.github.niu0506.player.ui.deletion.FileDeletionController
import io.github.niu0506.player.ui.deletion.PlaylistEditor
import io.github.niu0506.player.ui.external.AndroidExternalOpenPlatform
import io.github.niu0506.player.ui.external.ExternalOpenCoordinator
import io.github.niu0506.player.ui.external.ExternalOpenHost
import io.github.niu0506.player.ui.library.ScanCommands
import io.github.niu0506.player.ui.library.ScanFeedbackController
import io.github.niu0506.player.ui.library.ScanHost
import io.github.niu0506.player.ui.library.ScanUi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 删除协调器到界面的适配：把 [DeletionUi] 调用映射回 Activity 现有的渲染与提示。 */
internal class DeletionUiAdapter(private val activity: MainActivity) : DeletionUi {
    override fun syncAdapterPlayingState() = activity.syncAdapterPlayingState()

    override fun renderPlaylist(list: List<MediaItemData>) = activity.renderPlaylist(list)

    override fun rebuildQueue() {
        activity.controller?.let { activity.rebuildQueueIfNeeded(it) }
    }

    override fun rebuildQueueAndClearPending() {
        activity.controller?.let { activity.rebuildQueueAndClearPending(it) }
    }

    override fun syncPlaybackUi() = activity.syncPlaybackUi()

    override fun removeFromQueue(uri: Uri) {
        val ctrl = activity.controller ?: return
        val queueIndex = findMediaItemIndexByUri(
            mediaItemCount = ctrl.mediaItemCount,
            uriAt = { index -> ctrl.getMediaItemAt(index).localConfiguration?.uri },
            target = uri,
        )
        if (queueIndex >= 0) ctrl.removeMediaItem(queueIndex)
    }

    override fun showUndoHint(
        @StringRes messageRes: Int,
        arg: Int?,
        onAction: () -> Unit,
        onDismissed: () -> Unit,
    ): HintHandle? = activity.showHint(
        message = if (arg == null) activity.getString(messageRes) else activity.getString(messageRes, arg),
        long = true,
        kind = HintKind.SUCCESS,
        actionLabel = activity.getString(R.string.undo),
        onAction = onAction,
        onDismissed = onDismissed,
    )

    override fun snack(
        @StringRes messageRes: Int,
        arg: Int?,
        kind: HintKind,
        long: Boolean,
    ) {
        val message = if (arg == null) activity.getString(messageRes) else activity.getString(messageRes, arg)
        activity.snackMessage(message, long = long, kind = kind)
    }

    override fun showDeleteFileConfirm(item: MediaItemData, onConfirm: () -> Unit) {
        activity.showConfirmDialog(
            title = activity.getString(R.string.delete_file_title),
            message = activity.getString(R.string.delete_file_message, item.name),
            positive = activity.getString(R.string.delete_file_confirm),
            negative = activity.getString(R.string.cancel),
            destructive = true,
            onConfirm = onConfirm,
        )
    }

    override fun showBatchDeleteConfirm(
        selectedCount: Int,
        storeCount: Int,
        externalCount: Int,
        onConfirm: () -> Unit,
    ) {
        val message = when {
            storeCount > 0 && externalCount > 0 ->
                activity.getString(R.string.selection_delete_message_mixed, storeCount, externalCount)
            storeCount > 0 -> activity.getString(R.string.selection_delete_message_device, storeCount)
            else -> activity.getString(R.string.selection_delete_message_external, externalCount)
        }
        activity.showConfirmDialog(
            title = activity.getString(R.string.selection_delete_title),
            message = message,
            positive = activity.getString(R.string.selection_delete_confirm, selectedCount),
            negative = activity.getString(R.string.cancel),
            destructive = storeCount > 0,
            onConfirm = onConfirm,
        )
    }

    override fun exitSelection() = activity.exitSelection()
}

/** 组装删除与撤销协调器：列表写操作走仓库，文件删除走 Android 平台适配。 */
internal fun MainActivity.createDeletionCoordinator(): DeletionCoordinator {
    val ui = DeletionUiAdapter(this)
    return DeletionCoordinator(
        editor = object : PlaylistEditor {
            override fun getPlaylist(): List<MediaItemData> = repository.getPlaylist()

            override fun removeItem(uri: Uri): List<MediaItemData> =
                repository.removePlaylistItem(uri)

            override fun removeItems(uris: Collection<String>): List<MediaItemData> =
                repository.removePlaylistItems(uris)

            override fun restoreItem(item: MediaItemData, index: Int): List<MediaItemData> =
                repository.restorePlaylistItem(item, index)
        },
        playback = playback,
        ui = ui,
        cleaner = { uris, referenced -> discardManagedCopies(uris, referenced) },
        fileDeletionFactory = { callbacks ->
            FileDeletionController(
                pending = viewModel,
                platform = AndroidFileDeletePlatform(
                    context = this,
                    launchIntentSender = { sender ->
                        fileDeleteLauncher.launch(
                            androidx.activity.result.IntentSenderRequest.Builder(sender).build()
                        )
                    },
                    launchWritePermission = {
                        writeStoragePermission.launch(
                            android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                        )
                    },
                ),
                ui = ui,
                callbacks = callbacks,
                scope = lifecycleScope,
            )
        },
    )
}

/** 条目撤销窗口结束后，回收不再被播放列表引用的应用私有副本。 */
internal fun MainActivity.discardManagedCopies(uris: List<Uri>, referenced: List<String>) {
    if (uris.isEmpty()) return
    val removed = uris.map { it.toString() }
    val appContext = applicationContext
    lifecycleScope.launch(Dispatchers.IO) {
        // 条目移除后归还持久读授权，避免长期累计耗尽系统配额。
        ExternalMediaStore.releaseUnreferencedPersistedPermissions(appContext, removed, referenced)
        uris.forEach {
            ExternalMediaStore.deleteManagedCopyIfUnreferenced(appContext, it, referenced)
        }
    }
}

/** 扫描反馈编排已迁到 [ScanFeedbackController]；这里只保留一行委托。 */
internal fun MainActivity.startScan(silent: Boolean): Job = scanFeedback.onScanTapped(silent)

internal fun MainActivity.cancelScans() = scanFeedback.cancelScans()

internal fun MainActivity.handleScanOutcome(outcome: io.github.niu0506.player.ScanOutcome) =
    scanFeedback.onOutcome(outcome)

/** 扫描反馈控制器到界面的适配：把 [ScanUi] 调用映射回 Activity 现有的控件与提示。 */
internal class ScanUiAdapter(private val activity: MainActivity) : ScanUi {
    override fun setScanning(active: Boolean, manual: Boolean) {
        // 进入/退出扫描中都要取消「无新增」按钮恢复回调，避免文案被迟到回调覆盖。
        activity.mainHandler.removeCallbacks(activity.restoreScanButton)
        activity.scanInProgress = active
        val page = activity.binding.libraryPage
        if (active) {
            page.btnScan.text = if (manual) activity.getString(R.string.scanning) else activity.getString(R.string.scan_local)
            page.btnScan.isEnabled = !manual
            page.libProgress.visibility = if (manual || activity.playlist.isNotEmpty()) View.VISIBLE else View.GONE
            if (manual && activity.playlist.isEmpty()) activity.refreshLibraryChrome()
        } else {
            page.btnScan.text = activity.getString(R.string.scan_local)
            page.btnScan.isEnabled = true
            page.btnScan.alpha = 1f
            page.libProgress.visibility = View.GONE
            activity.refreshLibraryChrome()
        }
    }

    override fun flashScanButtonNoChange() {
        activity.binding.libraryPage.btnScan.setText(R.string.scan_no_new_media)
        activity.mainHandler.removeCallbacks(activity.restoreScanButton)
        activity.mainHandler.postDelayed(activity.restoreScanButton, MainActivity.INLINE_STATE_MS)
    }

    override fun showSilentAddedNotice(count: Int) {
        activity.showScanNotice(activity.getString(R.string.toast_scan_added_silent, count))
    }

    override fun showManualResultNotice(removedCount: Int, addedCount: Int) {
        val parts = mutableListOf<String>()
        if (removedCount > 0) {
            parts.add(activity.getString(R.string.toast_scan_removed, removedCount))
        }
        if (addedCount > 0) {
            parts.add(activity.getString(R.string.toast_scan_added, addedCount))
        }
        if (parts.isNotEmpty()) activity.showScanNotice(parts.joinToString("，"))
    }

    override fun showFailureBanner(onRetry: () -> Unit) {
        activity.showBanner(
            text = activity.getString(R.string.toast_scan_failed),
            kind = BannerKind.ERROR,
            durationMs = MainActivity.SCAN_NOTICE_HIDE_MS,
            actionLabel = activity.getString(R.string.action_retry),
            onAction = onRetry,
        )
    }

    override fun refreshLibraryChrome() = activity.refreshLibraryChrome()
}

/** 扫描终态联动：列表替换、队列重建与当前播放项同步。 */
internal class ScanHostAdapter(private val activity: MainActivity) : ScanHost {
    override fun replacePlaylist(list: List<MediaItemData>) = activity.renderPlaylist(list)

    override fun rebuildQueue() {
        // 空列表也交由 rebuildQueueIfNeeded 处理
        activity.controller?.let { activity.rebuildQueueAndClearPending(it) }
    }

    override fun syncAdapterPlayingState() = activity.syncAdapterPlayingState()
}

/** 组装扫描反馈控制器：扫描执行走应用级协调器，界面联动走当前 Activity。 */
internal fun MainActivity.createScanFeedback(): ScanFeedbackController {
    return ScanFeedbackController(
        commands = object : ScanCommands {
            override fun startScan(silent: Boolean): Job = scans.startScan(silent)

            override fun cancelScans() = scans.cancelScans()
        },
        ui = ScanUiAdapter(this),
        hasStoragePermission = this::hasStoragePermission,
        requestPermission = this::requestStoragePermission,
        host = ScanHostAdapter(this),
    )
}

/** 外部打开协调器到界面的适配：把 [ExternalOpenHost] 调用映射回 Activity 现有渲染与播放。 */
internal class ExternalOpenHostAdapter(private val activity: MainActivity) : ExternalOpenHost {
    override fun showImportingHint(): HintHandle? = activity.showHint(
        activity.getString(R.string.external_file_importing),
        kind = HintKind.INFO,
        persistent = true,
    )

    override fun snackCopyFailed() = activity.snackErrorLong(R.string.toast_external_file_copy_failed)

    override fun unknownName(): String = activity.getString(R.string.unknown_file)

    override fun indexOf(uri: String): Int = activity.indexOfUri(uri)

    override fun addPlaylistItem(item: MediaItemData): List<MediaItemData> =
        activity.repository.addPlaylistItem(item)

    override fun renderPlaylist(list: List<MediaItemData>) = activity.renderPlaylist(list)

    override fun rebuildQueue() {
        activity.controller?.let { activity.rebuildQueueIfNeeded(it) }
    }

    override fun playAt(index: Int) {
        val ctrl = activity.controller ?: return
        activity.playback.resetErrorCount()
        ctrl.seekTo(index, 0)
        ctrl.play()
    }

    override fun clearPendingPlayUri() {
        activity.pendingPlayUri = null
    }

    override fun clearConsumedIntent() {
        val current = activity.intent
        if (current?.action == Intent.ACTION_VIEW || current?.action == Intent.ACTION_SEND) {
            activity.intent = Intent(activity, MainActivity::class.java)
        }
    }
}

/** 组装外部打开协调器：导入与平台能力走 Android 适配，就绪闸门与消费走协调器。 */
internal fun MainActivity.createExternalOpen(): ExternalOpenCoordinator {
    return ExternalOpenCoordinator(
        scope = lifecycleScope,
        state = viewModel,
        platform = AndroidExternalOpenPlatform(this),
        host = ExternalOpenHostAdapter(this),
    )
}

/** 全屏沉浸时选择面板不弹底部提示。 */
internal val MainActivity.isImmersiveSelection: Boolean
    get() = surfaceController.isFullscreen && !surfaceController.isInPipMode

internal enum class BannerKind { INFO, ERROR }

internal fun MainActivity.showBanner(
    text: CharSequence,
    kind: BannerKind = BannerKind.INFO,
    durationMs: Long = MainActivity.SCAN_NOTICE_HIDE_MS,
    actionLabel: CharSequence? = null,
    onAction: (() -> Unit)? = null,
) {
    val page = binding.libraryPage
    val isError = kind == BannerKind.ERROR
    page.libBanner.visibility = View.VISIBLE
    page.libBanner.background = if (isError) ShapeBackgrounds.bannerError(this) else ShapeBackgrounds.banner(this)
    page.bannerText.text = text
    page.bannerText.setTextColor(
        ContextCompat.getColor(this, if (isError) R.color.on_error_container else R.color.text_primary)
    )
    page.bannerIcon.setImageResource(
        if (isError) R.drawable.ic_alert else R.drawable.ic_info
    )
    page.bannerIcon.imageTintList = android.content.res.ColorStateList.valueOf(
        ContextCompat.getColor(this, if (isError) R.color.error else R.color.primary)
    )
    if (!actionLabel.isNullOrBlank() && onAction != null) {
        page.bannerAction.visibility = View.VISIBLE
        page.bannerAction.text = actionLabel
        page.bannerAction.setTextColor(
            ContextCompat.getColor(this, if (isError) R.color.error else R.color.primary)
        )
        page.bannerAction.setOnClickListener {
            hideBanner()
            onAction()
        }
    } else {
        page.bannerAction.visibility = View.GONE
        page.bannerAction.setOnClickListener(null)
    }
    page.libBanner.setOnClickListener { hideBanner() }
    mainHandler.removeCallbacks(hideScanNoticeRunnable)
    if (durationMs > 0L) mainHandler.postDelayed(hideScanNoticeRunnable, durationMs)
}

/** 列表顶部的轻提示：扫描结果、数据加载失败等状态内联显示，不弹底部提示。 */
internal fun MainActivity.showScanNotice(
    text: CharSequence,
    durationMs: Long = MainActivity.SCAN_NOTICE_HIDE_MS,
) {
    showBanner(text, BannerKind.INFO, durationMs)
}

internal fun MainActivity.hideScanNotice() {
    hideBanner()
}

internal fun MainActivity.hideBanner() {
    mainHandler.removeCallbacks(hideScanNoticeRunnable)
    binding.libraryPage.libBanner.visibility = View.GONE
}

internal fun MainActivity.confirmResetLocalData() {
    showConfirmDialog(
        title = getString(R.string.reset_local_data),
        message = getString(R.string.reset_data_message),
        positive = getString(R.string.reset_data_confirm),
        negative = getString(R.string.cancel),
        destructive = true,
    ) { resetLocalData() }
}

internal fun MainActivity.resetLocalData() {
    val host = this
    // 取消扫描，避免旧扫描结果回填新库
    cancelScans()
    // 批量删除的排队项与待撤销删除随本地数据重置一并作废
    deletionCoordinator.reset()
    hideScanNotice()
    exitSelection()
    scanFeedback.onStopped()
    // 重置事务期间先收起本地渲染列表，避免用户继续点播旧队列。
    playlistLoaded = false
    renderPlaylist(emptyList())
    lifecycleScope.launch {
        // 重置事务在应用级协调器中完成：停播/禁写 → 重建数据库 → 恢复落盘。
        val ok = libraryReset.reset(host)
        if (isFinishing || isDestroyed) return@launch
        if (!ok) {
            playlistLoaded = true
            renderPlaylist(repository.getPlaylist())
            snackErrorLong(R.string.reset_data_failed)
            return@launch
        }
        // 极端情况下协调器清队后、界面点击又通过 MediaController 入了队，补一次兜底清队。
        controller?.clearMediaItems()
        playlistLoaded = true
        libraryChrome.onLoadResult(failed = false)
        renderPlaylist(repository.getPlaylist())
        snackSuccess(R.string.reset_data_done)
        if (hasStoragePermission()) {
            startScan(silent = false)
        } else {
            requestStoragePermission()
        }
    }
}

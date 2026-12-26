// 界面入口：列表 UI、服务连接、队列差分、扫描对账与断点恢复。
package io.github.niu0506.player.ui

import android.app.RecoverableSecurityException
import android.content.ComponentName
import android.content.Intent
import android.content.IntentSender
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.util.TypedValue
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.common.util.concurrent.ListenableFuture
import io.github.niu0506.player.LibraryScanCoordinator
import io.github.niu0506.player.PlayerApp
import io.github.niu0506.player.R
import io.github.niu0506.player.ScanOutcome
import io.github.niu0506.player.data.ExternalMediaStore
import io.github.niu0506.player.data.PlayerRepository
import io.github.niu0506.player.data.findMediaItemIndexByUri
import io.github.niu0506.player.data.formatTime
import io.github.niu0506.player.data.hasAnyMediaReadAccess
import io.github.niu0506.player.data.indexOfMediaUri
import io.github.niu0506.player.databinding.ActivityMainBinding
import io.github.niu0506.player.domain.DeleteStrategy
import io.github.niu0506.player.domain.MediaFilter
import io.github.niu0506.player.domain.MediaKind
import io.github.niu0506.player.domain.PendingDeletion
import io.github.niu0506.player.domain.PlaybackMode
import io.github.niu0506.player.domain.PlaylistOrderMode
import io.github.niu0506.player.domain.QueueEdit
import io.github.niu0506.player.domain.QueueItemSnapshot
import io.github.niu0506.player.domain.contiguousAddEnd
import io.github.niu0506.player.domain.displayFolderName
import io.github.niu0506.player.domain.displayedProgressValue
import io.github.niu0506.player.domain.extractPlayableUri
import io.github.niu0506.player.domain.fallbackQueueStartIndex
import io.github.niu0506.player.domain.formatSpeedLabel
import io.github.niu0506.player.domain.isMediaStoreMediaUri
import io.github.niu0506.player.domain.mediaKindOf
import io.github.niu0506.player.domain.mediaMatchesFilter
import io.github.niu0506.player.domain.mediaMatchesQuery
import io.github.niu0506.player.domain.planQueueDiff
import io.github.niu0506.player.domain.playbackModeConfig
import io.github.niu0506.player.domain.playbackModeOf
import io.github.niu0506.player.domain.resolveDeleteStrategy
import io.github.niu0506.player.domain.resumablePositionMs
import io.github.niu0506.player.domain.shouldCommitPendingDeletion
import io.github.niu0506.player.domain.shouldKeepLivePositionOnSelect
import io.github.niu0506.player.domain.shouldSeekOnRestore
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.model.mediaKey
import io.github.niu0506.player.playback.LibraryResetCoordinator
import io.github.niu0506.player.playback.PlaybackCoordinator
import io.github.niu0506.player.playback.PlayerService
import io.github.niu0506.player.playback.uriString
import io.github.niu0506.player.ui.common.ChromeMetrics
import io.github.niu0506.player.ui.common.HintHandle
import io.github.niu0506.player.ui.common.HintKind
import io.github.niu0506.player.ui.common.HintMetrics
import io.github.niu0506.player.ui.common.NavColors
import io.github.niu0506.player.ui.common.clearHintHost
import io.github.niu0506.player.ui.common.hasPlayableVideo
import io.github.niu0506.player.ui.common.isPlayingVideo
import io.github.niu0506.player.ui.common.showConfirmDialog
import io.github.niu0506.player.ui.common.showHint
import io.github.niu0506.player.ui.common.showItemActionsSheet
import io.github.niu0506.player.ui.common.showPlaybackModeSheet
import io.github.niu0506.player.ui.common.showSingleChoiceSheet
import io.github.niu0506.player.ui.common.showSortSheet
import io.github.niu0506.player.ui.common.showSpeedSheet
import io.github.niu0506.player.ui.common.showThemeSheet
import io.github.niu0506.player.ui.common.snackError
import io.github.niu0506.player.ui.common.snackErrorLong
import io.github.niu0506.player.ui.common.snackMessage
import io.github.niu0506.player.ui.common.snackSuccess
import io.github.niu0506.player.ui.library.LibraryAdapter
import io.github.niu0506.player.ui.nowplaying.GestureController
import io.github.niu0506.player.ui.nowplaying.PlayerSurfaceController
import io.github.niu0506.player.ui.nowplaying.showQueueSheet
import io.github.niu0506.player.ui.settings.ThemeController
import io.github.niu0506.player.update.UpdateManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.ArrayDeque
import java.util.Locale
import kotlin.math.abs

@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {
    private lateinit var binding: ActivityMainBinding
    private val shell by lazy { ChromeMetrics(this) }
    private lateinit var adapter: LibraryAdapter

    private enum class AppTab { MEDIA, PLAY, SETTINGS }

    private var currentTab: AppTab = AppTab.MEDIA
    private var lastContentTab: AppTab = AppTab.MEDIA
    private var selectionMode: Boolean = false
    private val selectedKeys = LinkedHashSet<String>()
    private var searchActive: Boolean = false
    private var libraryFilter: MediaFilter = MediaFilter.ALL
    private var scanInProgress: Boolean = false

    /** 仅作为 Repository 权威列表的渲染快照，所有写操作都经 Repository 原子命令完成。 */
    private var playlist: List<MediaItemData> = emptyList()

    private var controllerFuture: ListenableFuture<MediaController>? = null

    /** 与 [PlayerService] 的连接；onStart 创建、onStop 释放。 */
    private var controller: MediaController? = null

    private val viewModel: MainViewModel by viewModels()

    private var playlistLoaded: Boolean
        get() = viewModel.playlistLoaded
        set(value) {
            viewModel.playlistLoaded = value
        }

    /** 由 ACTION_VIEW / ACTION_SEND 带入、等待控制器就绪后入队播放的媒体。 */
    private var pendingOpenUri: Uri?
        get() = viewModel.pendingOpenUri
        set(value) {
            viewModel.pendingOpenUri = value
        }

    private var pendingOpenName: String?
        get() = viewModel.pendingOpenName
        set(value) {
            viewModel.pendingOpenName = value
        }

    /** 控制器重连或启动扫描期间点选的条目；就绪后补播，避免点击被丢弃。 */
    private var pendingPlayUri: String?
        get() = viewModel.pendingPlayUri
        set(value) {
            viewModel.pendingPlayUri = value
        }

    private lateinit var updateManager: UpdateManager
    private lateinit var gestures: GestureController
    private lateinit var surfaceController: PlayerSurfaceController

    private val appContainer
        get() = (application as PlayerApp).container

    private val playback: PlaybackCoordinator
        get() = appContainer.playbackCoordinator

    private val libraryReset: LibraryResetCoordinator
        get() = appContainer.libraryResetCoordinator

    private val scans: LibraryScanCoordinator
        get() = appContainer.libraryScanCoordinator

    private val repository: PlayerRepository
        get() = appContainer.playerRepository

    private companion object {
        const val MEDIA_CHANGE_DEBOUNCE_MS = 800L

        const val SCAN_NOTICE_HIDE_MS = 4_000L

        /** 按钮内联状态的显示时长。 */
        const val INLINE_STATE_MS = 2_000L

        /** 「播放中」进度文本的刷新间隔，与播放器自身的时间刷新一致。 */
        const val PROGRESS_REFRESH_INTERVAL_MS = 1_000L

        /** MediaStore.createDeleteRequest 的单次请求上限，避免 Binder 请求过大。 */
        const val SYSTEM_DELETE_BATCH_SIZE = 200

        val speedLevels = floatArrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f, 3.0f)

        const val KEY_STATE_TAB = "inkglow.tab"
        const val KEY_STATE_LAST_CONTENT = "inkglow.lastContentTab"
        const val KEY_STATE_FILTER = "inkglow.filter"

        const val TAG = "MainActivity"
    }

    private var pendingDeletion: PendingDeletion? = null

    private var deleteHint: HintHandle? = null

    private data class PendingBatchRemoval(val entries: List<Pair<MediaItemData, Int>>)

    private var pendingBatchRemoval: PendingBatchRemoval? = null
    private var batchDeleteHint: HintHandle? = null
    private var stateActionHandler: (() -> Unit)? = null
    private var libraryLoading: Boolean = false
    /** 本地数据库初次加载失败：媒体库区展示错误态与重试入口，避免永久停在加载中。 */
    private var libraryLoadFailed: Boolean = false
    private var permissionDeniedCount: Int = 0
    private var updateStatusResetRunnable: Runnable? = null
    private var externalImportJob: Job? = null
    private var playlistOrderJob: Job? = null

    /** 播放列表全部失败时的阻断提示；同时只保留一个。 */
    private var playbackFailedDialog: AlertDialog? = null

    /** 播放队列底部抽屉；进入小窗/全屏前必须主动收起，避免悬浮窗遮挡或残留。 */
    private var queueSheet: BottomSheetDialog? = null

    private val restoreScanButton = Runnable { binding.libraryPage.btnScan.setText(R.string.scan_local) }

    private val notifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private val storagePermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        if (hasStoragePermission()) {
            permissionDeniedCount = 0
            startScan(silent = false)
        } else {
            permissionDeniedCount++
            snackError(R.string.toast_permission_denied)
            refreshLibraryChrome()
        }
    }

    /** 等待系统删除确认或写入授权的文件；授权返回后继续删除。 */
    private var pendingFileDeleteUri: Uri?
        get() = viewModel.pendingFileDeleteUri
        set(value) {
            viewModel.pendingFileDeleteUri = value
        }
    private var pendingBatchDeleteUris: List<Uri>?
        get() = viewModel.pendingBatchDeleteUris
        set(value) {
            viewModel.pendingBatchDeleteUris = value
        }
    /** 只保留在 ViewModel 中的后续批次，避免把数千 URI 写进 SavedState Bundle。 */
    private var pendingBatchDeleteRemainderUris: List<Uri>?
        get() = viewModel.pendingBatchDeleteRemainderUris
        set(value) {
            viewModel.pendingBatchDeleteRemainderUris = value
        }
    /** Android 10 及以下批量删除：一次只推进一项，等授权/确认回来再处理下一项。 */
    private val queuedFileDeletes = ArrayDeque<Uri>()
    private var queuedFileDeleteRunning = false
    private var pendingDeleteCompletion: (() -> Unit)? = null

    private val fileDeleteLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val batch = pendingBatchDeleteUris
        val uri = pendingFileDeleteUri
        pendingFileDeleteUri = null
        pendingBatchDeleteUris = null
        if (batch != null) {
            if (result.resultCode == RESULT_OK) {
                onBatchFilesDeleted(batch)
                requestNextSystemDeleteBatch()
            } else {
                pendingBatchDeleteRemainderUris = null
                snackMessage(getString(R.string.delete_file_cancelled))
            }
            return@registerForActivityResult
        }
        if (uri == null) return@registerForActivityResult
        if (result.resultCode == RESULT_OK) {
            onFileDeleteApproved(uri)
        } else {
            snackMessage(getString(R.string.delete_file_cancelled))
            finishDeleteAttempt()
        }
    }

    /** API 28 及以下删除公共存储文件所需的写权限。 */
    private val writeStoragePermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        val uri = pendingFileDeleteUri
        pendingFileDeleteUri = null
        when {
            !granted -> {
                snackErrorLong(R.string.delete_file_permission_denied)
                // 用户拒绝了写权限，整个批次继续问也没有意义，直接终止排队。
                queuedFileDeletes.clear()
                finishDeleteAttempt()
            }
            uri != null -> deleteFileOnLegacy(uri)
            else -> finishDeleteAttempt()
        }
    }

    /**
     * 删除条目，并从播放列表与队列中移除。
     *
     * [undoable] 为 false 时表示文件已被真正删除：立即清理进度，不再提供撤销。
     */
    private fun removeItemFromPlaylist(index: Int, undoable: Boolean = true) {
        if (index !in playlist.indices) return
        // 上一笔删除先落定，避免撤销窗口叠加
        deleteHint?.dismiss()
        pendingDeletion?.let(::commitPendingDeletion)
        batchDeleteHint?.dismiss()
        pendingBatchRemoval?.let(::commitPendingBatchRemoval)
        val item = playlist[index]

        // 用 URI 定位队列项，避免列表/队列错位时误删
        val ctrl = controller
        if (ctrl != null) {
            val queueIndex = findMediaItemIndexByUri(
                mediaItemCount = ctrl.mediaItemCount,
                uriAt = { i -> ctrl.getMediaItemAt(i).localConfiguration?.uri },
                target = item.uri,
            )
            if (queueIndex >= 0) ctrl.removeMediaItem(queueIndex)
        }

        val updated = repository.removePlaylistItem(item.uri)
        syncAdapterPlayingState()
        renderPlaylist(updated)
        if (!undoable) {
            // 文件已删除，撤销无法恢复，直接清理进度
            deleteHint = null
            pendingDeletion = null
            playback.dropProgress(item.uri.toString())
            snackSuccess(R.string.toast_deleted)
            return
        }
        // 进度延后清理：撤销窗口内仍可恢复，窗口结束才真正删除。
        // 关闭回调必须捕获「这一笔」而不是捕获方法：提示收起有退出动画，上一条的
        // 回调会晚于新一笔入队才执行，捕获方法就会拿它去结算新那笔。
        val pending = PendingDeletion(item, index)
        pendingDeletion = pending
        deleteHint = showHint(
            message = getString(R.string.toast_deleted),
            long = true,
            kind = HintKind.SUCCESS,
            actionLabel = getString(R.string.undo),
            onAction = { undoDelete() },
            onDismissed = { commitPendingDeletion(pending) },
        )
    }

    private fun undoDelete() {
        val pending = pendingDeletion ?: return
        pendingDeletion = null
        // 撤销窗口内扫描可能已把该文件加回，避免重复插入
        if (indexOfUri(pending.item.uri.toString()) < 0) {
            val updated = repository.restorePlaylistItem(pending.item, pending.index)
            renderPlaylist(updated)
            controller?.let(::rebuildQueueIfNeeded)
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
        discardManagedCopies(listOf(dismissed.item.uri))
    }

    /**
     * 删除媒体文件：Android 11+ 统一弹系统删除确认，低版本按各自规则取得授权。
     *
     * 走哪条路由纯函数 [resolveDeleteStrategy] 决定（单测覆盖版本边界）；每个分支里
     * 仍保留字面的 `Build.VERSION.SDK_INT >= X` 判断 —— lint 的 NewApi 检查要靠它
     * 证明调用安全，写成 `strategy == ... && SDK_INT >= X` 的复合条件会误报。
     */
    private fun deleteMediaFile(uri: Uri, onFinished: (() -> Unit)? = null) {
        pendingDeleteCompletion = onFinished
        when (resolveDeleteStrategy(Build.VERSION.SDK_INT, hasLegacyWritePermission())) {
            DeleteStrategy.SYSTEM_DELETE_REQUEST -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) requestSystemDelete(uri)
            }

            DeleteStrategy.DIRECT_DELETE_WITH_CONSENT -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    deleteFileOnQ(uri, allowConsent = true)
                }
            }

            DeleteStrategy.DIRECT_DELETE_LEGACY -> deleteFileOnLegacy(uri)

            DeleteStrategy.REQUEST_WRITE_PERMISSION -> {
                pendingFileDeleteUri = uri
                writeStoragePermission.launch(
                    android.Manifest.permission.WRITE_EXTERNAL_STORAGE
                )
            }
        }
    }

    /** Android 11+：请求系统删除确认；非媒体库 URI 无法走系统删除，保留条目并提示失败。 */
    @RequiresApi(Build.VERSION_CODES.R)
    private fun requestSystemDelete(uri: Uri) {
        val request = runCatching {
            MediaStore.createDeleteRequest(contentResolver, listOf(uri)).intentSender
        }.getOrElse {
            snackErrorLong(R.string.delete_file_failed)
            finishDeleteAttempt()
            return
        }
        launchDeleteRequest(uri, request)
    }

    /** 结束当前一次删除尝试并推进后续排队项。 */
    private fun finishDeleteAttempt() {
        val callback = pendingDeleteCompletion
        pendingDeleteCompletion = null
        callback?.invoke()
    }

    private fun launchDeleteRequest(uri: Uri, intentSender: IntentSender) {
        pendingFileDeleteUri = uri
        fileDeleteLauncher.launch(IntentSenderRequest.Builder(intentSender).build())
    }

    /** Android 10：先直接删除，系统要求确认时抛出可恢复异常并复用同一确认流程。 */
    @RequiresApi(Build.VERSION_CODES.Q)
    private fun deleteFileOnQ(uri: Uri, allowConsent: Boolean) {
        lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                try {
                    if (contentResolver.delete(uri, null, null) > 0) {
                        FileDeletion.Done
                    } else {
                        FileDeletion.Failed
                    }
                } catch (e: RecoverableSecurityException) {
                    if (allowConsent) {
                        FileDeletion.NeedsConsent(e.userAction.actionIntent.intentSender)
                    } else {
                        FileDeletion.Failed
                    }
                } catch (_: SecurityException) {
                    FileDeletion.Failed
                }
            }
            when (outcome) {
                FileDeletion.Done -> {
                    onFileDeleted(uri)
                    finishDeleteAttempt()
                }
                is FileDeletion.NeedsConsent -> launchDeleteRequest(uri, outcome.intentSender)
                FileDeletion.Failed -> {
                    snackErrorLong(R.string.delete_file_failed)
                    finishDeleteAttempt()
                }
            }
        }
    }

    /** Android 9 及以下：写权限已授予，直接删除。 */
    private fun deleteFileOnLegacy(uri: Uri) {
        lifecycleScope.launch {
            val deleted = withContext(Dispatchers.IO) {
                runCatching { contentResolver.delete(uri, null, null) > 0 }.getOrDefault(false)
            }
            if (deleted) onFileDeleted(uri) else snackErrorLong(R.string.delete_file_failed)
            finishDeleteAttempt()
        }
    }

    /** 系统删除确认通过后继续：仅 Android 10 需要按授权重试一次删除。 */
    private fun onFileDeleteApproved(uri: Uri) {
        // 仅 Android 10 需要按授权重试；11+ 的系统删除请求已完成实际删除。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.R
        ) {
            deleteFileOnQ(uri, allowConsent = false)
            return
        }
        // Android 11+ 的系统删除请求已完成实际删除
        onFileDeleted(uri)
        finishDeleteAttempt()
    }

    /** 文件已删除：同步移除列表条目与播放进度，撤销窗口不再生效。 */
    private fun onFileDeleted(uri: Uri) {
        val index = indexOfUri(uri.toString())
        if (index >= 0) {
            removeItemFromPlaylist(index, undoable = false)
        } else {
            playback.dropProgress(uri.toString())
            snackSuccess(R.string.toast_deleted)
        }
        discardManagedCopies(listOf(uri))
    }

    private fun hasLegacyWritePermission(): Boolean =
        ContextCompat.checkSelfPermission(
            this, android.Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED

    /** 删除结果：成功、需用户授权（携带授权入口）或失败。 */
    private sealed interface FileDeletion {
        data object Done : FileDeletion

        class NeedsConsent(val intentSender: IntentSender) : FileDeletion

        data object Failed : FileDeletion
    }

    private fun submitPlaylist() {
        adapter.submitList(playlist.toList())
    }

    private fun renderPlaylist(snapshot: List<MediaItemData>) {
        playlist = snapshot
        pruneSelection()
        val mode = repository.getPlaylistOrderMode()
        adapter.grouped = mode == PlaylistOrderMode.DEFAULT
        adapter.filter = libraryFilter
        adapter.query = if (searchActive) binding.libraryPage.searchInput.text?.toString().orEmpty() else ""
        adapter.searchMode = searchActive
        submitPlaylist()
        refreshLibraryChrome()
        syncPlaybackUi()
        if (::surfaceController.isInitialized && !surfaceController.isImmersive && !surfaceController.animationRunning()) {
            alignSurfaceForNowPlaying(animated = false)
        }
    }

    /** 仅在「正在播放视频」时保持屏幕常亮；纯音频不阻止系统息屏。 */
    private fun updateKeepScreenOn() {
        val ctrl = controller
        binding.playerView.keepScreenOn = ctrl.isPlayingVideo()
    }

    /** 没有可用视频轨时禁用小窗按钮；暂停状态下仍可进入小窗。 */
    private fun updatePipButtonState() {
        val enabled = controller.hasPlayableVideo()
        val pip = binding.nowPlayingPage.npToolPip
        pip.isEnabled = enabled
        pip.alpha = if (enabled) 1f else 0.45f
    }

    /** 全部文件都无法播放：用弹窗给出明确出路，而不是一条转瞬即逝的提示。 */
    private fun showPlaybackAllFailedDialog() {
        if (isFinishing || isDestroyed) return
        if (playbackFailedDialog?.isShowing == true) return
        val dialog = showConfirmDialog(
            title = getString(R.string.playback_all_failed_title),
            message = getString(R.string.toast_playback_error_all_failed),
            positive = getString(R.string.scan_local),
            negative = getString(R.string.cancel),
        ) {
            if (hasStoragePermission()) startScan(silent = false) else requestStoragePermission()
        }
        dialog.setOnDismissListener {
            if (playbackFailedDialog === dialog) playbackFailedDialog = null
        }
        playbackFailedDialog = dialog
        dialog.show()
    }

    private fun syncAdapterPlayingState() {
        adapter.setCurrentPlaying(
            controller?.currentMediaItem.uriString,
            controller?.isPlaying == true
        )
        syncPlaybackUi()
    }

    private fun updateDurationAt(uri: String, duration: Long) {
        val index = indexOfUri(uri)
        if (index < 0 || playlist[index].duration == duration) return
        val updated = repository.updatePlaylistDuration(playlist[index].uri, duration)
        playlist = updated
        val updatedIndex = indexOfUri(uri)
        if (updatedIndex < 0) return
        // 差分中或列表未同步时退回整表提交，避免被旧结果覆盖
        if (adapter.isDiffing || !adapter.updateItem(playlist[updatedIndex])) submitPlaylist()
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private fun indexOfUri(uri: String): Int = indexOfMediaUri(playlist, uri)

    /**
     * 列表里显示的进度。
     *
     * 当前条目的实时位置与已落盘完成标记如何取舍见 [displayedProgressValue]。
     */
    private fun displayedProgress(uri: String): Long {
        val stored = repository.getProgress(uri) ?: 0L
        val ctrl = controller ?: return stored
        if (ctrl.currentMediaItem?.uriString?.let(::mediaKey) != mediaKey(uri)) return stored
        val live = ctrl.currentPosition
        if (live <= 0L) return stored
        return displayedProgressValue(stored, live, ctrl.duration)
    }

    /** 播放中每秒刷新当前条目的进度文本，让它跟着播放器走。 */
    private val progressRefreshRunnable = object : Runnable {
        override fun run() {
            val ctrl = controller
            if (ctrl != null && ctrl.isPlaying) {
                adapter.refreshProgress(ctrl.currentMediaItem.uriString)
                updatePlaybackProgressOnly(ctrl)
            }
            mainHandler.postDelayed(this, PROGRESS_REFRESH_INTERVAL_MS)
        }
    }

    private fun scheduleProgressRefresh() {
        mainHandler.removeCallbacks(progressRefreshRunnable)
        mainHandler.postDelayed(progressRefreshRunnable, PROGRESS_REFRESH_INTERVAL_MS)
    }

    private fun cancelProgressRefresh() {
        mainHandler.removeCallbacks(progressRefreshRunnable)
    }

    /** 首次加载时直接采用仓库权威列表；加载失败期间的草稿已由仓库合并并重排。 */
    private fun loadPlaylist() {
        playlist = repository.getPlaylist()
        // 旧版本从不删除私有副本；列表加载完成后按引用关系回收历史孤儿文件。
        val referenced = playlist.map { it.uri.toString() }
        val appContext = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            ExternalMediaStore.pruneOrphans(appContext, referenced)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            syncAdapterPlayingState()
            updatePipButtonState()
            surfaceController.refreshInfoBarContent()
            surfaceController.refreshPipParams()
            binding.nowPlayingPage.npScroll.scrollTo(0, 0)
            alignSurfaceForNowPlaying()
            // 断点续播由 PlayerService 完成：界面退后台会释放控制器
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncAdapterPlayingState()
            updateKeepScreenOn()
            updatePipButtonState()
            surfaceController.refreshPipParams()
            surfaceController.onPlaybackStateChanged()
            if (!isPlaying) {
                // 服务侧已落盘，这里只刷新界面
                adapter.refreshProgress(controller?.currentMediaItem?.uriString)
                controller?.let { updatePlaybackProgressOnly(it) }
                cancelProgressRefresh()
            } else {
                scheduleProgressRefresh()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (playbackState == Player.STATE_READY) {
                // 按 uri 回填时长：队列下标在队列尚未与列表对齐时会指错条目
                val uri = controller?.currentMediaItem?.uriString
                val duration = controller?.duration ?: C.TIME_UNSET
                if (uri != null && duration != C.TIME_UNSET && duration > 0) {
                    updateDurationAt(uri, duration)
                }
            }
            updatePipButtonState()
            surfaceController.onPlaybackStateChanged()
            syncPlaybackUi()
            controller?.let { updatePlaybackProgressOnly(it) }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            // 倍速由服务侧持有，重连后同步按钮文案
            syncPlaybackUi()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            updateKeepScreenOn()
            updatePipButtonState()
            surfaceController.refreshPipParams()
        }

        override fun onTracksChanged(tracks: Tracks) {
            // 视频尺寸要等首帧解码，轨道信息更早可用：据此提前放行小窗
            updatePipButtonState()
            surfaceController.refreshPipParams()
            syncPlaybackUi()
        }

        override fun onRepeatModeChanged(repeatMode: Int) {
            syncPlaybackUi()
        }

        override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
            syncPlaybackUi()
        }
    }

    private fun buildMediaItem(item: MediaItemData): MediaItem =
        MediaItem.Builder()
            .setUri(item.uri)
            .setMediaMetadata(
                MediaMetadata.Builder().setTitle(item.name).build()
            )
            .build()

    private fun queueMatchesPlaylist(ctrl: MediaController): Boolean {
        if (ctrl.mediaItemCount != playlist.size) return false
        for (i in playlist.indices) {
            val queueItem = ctrl.getMediaItemAt(i)
            val queueUri = queueItem.uriString ?: return false
            if (mediaKey(queueUri) != mediaKey(playlist[i].uri.toString())) return false
            val queueTitle = queueItem.mediaMetadata.title?.toString()
            if (queueTitle != null && queueTitle != playlist[i].name) return false
        }
        return true
    }

    private fun rebuildQueueAndClearPending(ctrl: MediaController) {
        rebuildQueueIfNeeded(ctrl)
        if (queueMatchesPlaylist(ctrl)) {
            playback.clearAllPendingDrops()
        }
    }

    /** 差分更新队列，避免整体重建导致断音；必要时才整体重建。 */
    private fun rebuildQueueIfNeeded(ctrl: MediaController) {
        if (queueMatchesPlaylist(ctrl)) return
        if (playlist.isEmpty()) {
            ctrl.setMediaItems(emptyList())
            return
        }

        val currentItem = ctrl.currentMediaItem
        val curUri = currentItem.uriString
        val curPos = ctrl.currentPosition
        val curIdx = curUri?.let(::indexOfUri) ?: -1

        val queue = (0 until ctrl.mediaItemCount).map { index ->
            val item = ctrl.getMediaItemAt(index)
            QueueItemSnapshot(
                uri = item.uriString.orEmpty(),
                title = item.mediaMetadata.title?.toString(),
            )
        }
        val target = playlist.map { QueueItemSnapshot(it.uri.toString(), it.name) }
        val plan = planQueueDiff(queue, target, curUri)

        // 当前项被移除或状态异常时整体重建
        if (plan.requiresFullReset || (currentItem != null && curUri == null)) {
            val items = playlist.map(::buildMediaItem)
            if (curIdx >= 0) {
                // 仅在当前项仍在列表时先落盘
                playback.flushCurrentPosition()
                ctrl.setMediaItems(items, curIdx, curPos)
            } else {
                // 当前项已被删除：从旧当前下标对应的后继开始，保持与单条删除一致的顺延语义；
                // 不能走无参 setMediaItems(items)，那会无条件回到第一首。
                ctrl.setMediaItems(
                    items,
                    fallbackQueueStartIndex(
                        oldQueueUris = queue.map { it.uri },
                        currentIndex = ctrl.currentMediaItemIndex,
                        targetUris = playlist.map { it.uri.toString() },
                    ),
                    C.TIME_UNSET,
                )
            }
            return
        }

        // 下标按执行到该步时的队列状态计算，必须顺序执行；
        // 连续插入合并为一次 addMediaItems，避免多次队列回调。
        var cursor = 0
        while (cursor < plan.edits.size) {
            val edit = plan.edits[cursor]
            if (edit is QueueEdit.Add) {
                val startIndex = edit.index
                val items = mutableListOf<MediaItem>()
                val end = contiguousAddEnd(plan.edits, cursor)
                while (cursor < end) {
                    val add = plan.edits[cursor] as QueueEdit.Add
                    items += buildMediaItem(playlist[add.index])
                    cursor++
                }
                ctrl.addMediaItems(startIndex, items)
            } else {
                when (edit) {
                    is QueueEdit.Remove -> ctrl.removeMediaItem(edit.index)
                    is QueueEdit.Move -> ctrl.moveMediaItem(edit.fromIndex, edit.toIndex)
                    is QueueEdit.Replace -> ctrl.replaceMediaItem(edit.index, buildMediaItem(playlist[edit.index]))
                    is QueueEdit.Add -> error("队列插入已在上面的合并分支处理")
                }
                cursor++
            }
        }
    }

    /**
     * 列表点击播放。
     *
     * 启动阶段（控制器重连、仓库加载、静默扫描）界面已可交互，但队列可能尚未就绪：
     * 此时先暂存点击，等 [onStart] 的初始化流程补齐队列后再播，避免点击丢失或按下标误播。
     */
    private fun playSelectedMedia(uri: String) {
        val ctrl = controller
        if (ctrl == null || !playlistLoaded) {
            pendingPlayUri = uri
            return
        }
        val index = indexOfUri(uri)
        if (index < 0) {
            pendingPlayUri = null
            return
        }
        pendingPlayUri = null
        // 队列可能还没与列表对齐（如服务重建后为空），先补齐再按下标 seek
        rebuildQueueIfNeeded(ctrl)
        if (index !in 0 until ctrl.mediaItemCount) return
        playback.resetErrorCount()
        playback.flushCurrentPosition()
        seekToResume(index)
        ctrl.play()
    }

    /** 初始化流程结束后补播用户在控制器就绪前点选的条目。 */
    private fun playPendingSelection() {
        val pending = pendingPlayUri ?: return
        pendingPlayUri = null
        playSelectedMedia(pending)
    }

    /**
     * 按播放记忆定位到 [index]：有断点回到断点，无断点回到条目开头。
     *
     * [restoring] 为 true 表示这是界面「恢复上次播放」。两条路径都以服务侧的实时位置为准，
     * 不把正在播放的进度退回可能过期的落盘断点（见 [shouldSeekOnRestore] 与
     * [shouldKeepLivePositionOnSelect]）。
     */
    private fun seekToResume(index: Int, restoring: Boolean = false) {
        val ctrl = controller ?: return
        val item = playlist.getOrNull(index)
        val pos = item?.let {
            resumablePositionMs(repository.getProgress(it.uri.toString()), it.duration)
        }
        val isCurrentItem = ctrl.currentMediaItemIndex == index
        val livePosition = ctrl.currentPosition
        val ended = ctrl.playbackState == Player.STATE_ENDED
        if (restoring) {
            if (!shouldSeekOnRestore(pos != null, isCurrentItem, livePosition)) return
        } else if (shouldKeepLivePositionOnSelect(isCurrentItem, ended, livePosition)) {
            return
        }
        if (pos != null) ctrl.seekTo(index, pos)
        else ctrl.seekToDefaultPosition(index)
    }

    private fun restoreLastPlayed() {
        val ctrl = controller ?: return
        // 用户已点选待播条目时不再抢占当前项
        if (pendingPlayUri != null) return
        if (ctrl.playWhenReady || ctrl.isPlaying) return
        val lastUri = repository.getLastItem() ?: return
        val idx = indexOfUri(lastUri)
        if (idx !in playlist.indices) return

        seekToResume(idx, restoring = true)
        syncAdapterPlayingState()
    }

    private fun setupControllerExtras() {
        val mini = binding.miniPlayer
        // 整条迷你栏可点开播放页；文字区同样可点，让标题成为最自然的命中目标。
        mini.root.setOnClickListener { openNowPlaying() }
        mini.miniTextArea.setOnClickListener { openNowPlaying() }
        mini.miniPlayPause.setOnClickListener { togglePlayPause() }
        mini.miniNext.setOnClickListener { skipNext() }

        val np = binding.nowPlayingPage
        np.npCollapse.setOnClickListener { collapseNowPlaying() }
        np.npQueueBtn.setOnClickListener { showQueueSheetUi() }
        np.npNextup.setOnClickListener { showQueueSheetUi() }
        np.npEmptyAction.setOnClickListener { selectTab(AppTab.MEDIA) }
        np.npPrev.setOnClickListener { skipPrevious() }
        np.npPlayPause.setOnClickListener { togglePlayPause() }
        np.npNext.setOnClickListener { skipNext() }
        np.npToolMode.setOnClickListener { openPlaybackModeSheet() }
        np.npToolSpeed.setOnClickListener { showSpeedSelection() }
        np.npToolAudio.setOnClickListener {
            showTrackSelection(C.TRACK_TYPE_AUDIO, R.string.track_select_audio_title)
        }
        np.npToolSubtitle.setOnClickListener {
            showTrackSelection(C.TRACK_TYPE_TEXT, R.string.track_select_subtitle_title)
        }
        np.npToolPip.setOnClickListener { surfaceController.enterPipMode() }
        np.npToolFullscreen.setOnClickListener { surfaceController.setFullscreen(true) }
        np.npSeek.onSeek = { targetMs -> seekFromUser(targetMs) }
        np.npSeek.onScrubStateChanged = { scrubbing -> onScrubStateChanged(scrubbing) }
        np.npSeek.onScrubChanged = { targetMs -> onScrubTargetChanged(targetMs, fullscreen = false) }
        np.npScroll.setOnScrollChangeListener { _, _, _, _, _ ->
            if (currentTab == AppTab.PLAY && !surfaceController.isImmersive &&
                surfaceController.mode == PlayerSurfaceController.SurfaceMode.EXPANDED &&
                surfaceController.animationRunning().not()
            ) {
                surfaceController.alignToCurrentSurface()
            }
        }

        val chrome = binding.playerChrome
        chrome.fsBack.setOnClickListener { surfaceController.setFullscreen(false) }
        chrome.fsPrev.setOnClickListener {
            skipPrevious()
            surfaceController.showChrome()
        }
        chrome.fsPlayPause.setOnClickListener {
            togglePlayPause()
            surfaceController.showChrome()
        }
        chrome.fsNext.setOnClickListener {
            skipNext()
            surfaceController.showChrome()
        }
        chrome.fsMode.setOnClickListener {
            openPlaybackModeSheet()
            surfaceController.showChrome()
        }
        chrome.fsSpeed.setOnClickListener {
            showSpeedSelection()
            surfaceController.showChrome()
        }
        chrome.fsAudio.setOnClickListener {
            showTrackSelection(C.TRACK_TYPE_AUDIO, R.string.track_select_audio_title)
            surfaceController.showChrome()
        }
        chrome.fsSubtitle.setOnClickListener {
            showTrackSelection(C.TRACK_TYPE_TEXT, R.string.track_select_subtitle_title)
            surfaceController.showChrome()
        }
        chrome.fsPip.setOnClickListener { surfaceController.enterPipMode() }
        chrome.fsSeek.onSeek = { targetMs -> seekFromUser(targetMs) }
        chrome.fsSeek.onScrubStateChanged = { scrubbing -> onScrubStateChanged(scrubbing) }
        chrome.fsSeek.onScrubChanged = { targetMs -> onScrubTargetChanged(targetMs, fullscreen = true) }
    }

    private fun syncSpeedLabel() {
        val speed = controller?.playbackParameters?.speed ?: return
        val label = formatSpeedLabel(speed)
        binding.nowPlayingPage.npToolSpeed.text = label
        binding.playerChrome.fsSpeed.text = label
    }

    private fun showSpeedSelection() {
        val ctrl = controller ?: return
        showSpeedSheet(
            levels = speedLevels,
            selectedSpeed = ctrl.playbackParameters.speed,
            immersive = isImmersiveSelection,
        ) { speed ->
            controller?.setPlaybackSpeed(speed)
            syncPlaybackUi()
        }
    }

    /** 选择面板中的一项：自动 / 关闭 / 具体轨道。 */
    private data class TrackSheetOption(
        val label: String,
        val override: TrackSelectionOverride? = null,
        val disabled: Boolean = false,
    )

    @OptIn(UnstableApi::class)
    private fun showTrackSelection(trackType: Int, @StringRes titleRes: Int) {
        val ctrl = controller ?: return
        val params = ctrl.trackSelectionParameters
        val disabled = params.disabledTrackTypes.contains(trackType)
        val override = params.overrides.values.firstOrNull { it.type == trackType }
        val isText = trackType == C.TRACK_TYPE_TEXT

        val options = mutableListOf<TrackSheetOption>()
        // 字幕可关闭；音轨不提供关闭，避免静音后难恢复
        if (isText) {
            options += TrackSheetOption(getString(R.string.track_off), disabled = true)
        }
        options += TrackSheetOption(getString(R.string.track_auto))
        val autoIndex = options.lastIndex

        var selectedIndex = if (disabled) 0 else autoIndex
        var concreteCount = 0
        for (group in ctrl.currentTracks.groups) {
            if (group.type != trackType || !group.isSupported) continue
            for (trackIndex in 0 until group.length) {
                if (!group.isTrackSupported(trackIndex)) continue
                concreteCount++
                val optionIndex = options.size
                options += TrackSheetOption(
                    label = trackLabel(group.getTrackFormat(trackIndex), concreteCount),
                    override = TrackSelectionOverride(group.mediaTrackGroup, trackIndex),
                )
                val isSelected = if (override != null) {
                    override.mediaTrackGroup == group.mediaTrackGroup &&
                        override.trackIndices.firstOrNull() == trackIndex
                } else {
                    group.isTrackSelected(trackIndex)
                }
                if (isSelected) selectedIndex = optionIndex
            }
        }
        if (concreteCount == 0) {
            // 没有可选轨道：在面板内显示空态，不用底部提示打断
            showSingleChoiceSheet(
                title = getString(titleRes),
                options = emptyList(),
                selectedIndex = 0,
                immersive = isImmersiveSelection,
                emptyHint = getString(R.string.track_empty_hint),
                onSelected = {},
            )
            return
        }

        showSingleChoiceSheet(
            title = getString(titleRes),
            options = options.map { it.label },
            selectedIndex = selectedIndex,
            immersive = isImmersiveSelection,
        ) { index ->
            val option = options[index]
            val newParams = params.buildUpon().apply {
                when {
                    option.disabled -> {
                        clearOverridesOfType(trackType)
                        setTrackTypeDisabled(trackType, true)
                    }
                    option.override != null -> {
                        setTrackTypeDisabled(trackType, false)
                        setOverrideForType(option.override)
                    }
                    else -> {
                        clearOverridesOfType(trackType)
                        setTrackTypeDisabled(trackType, false)
                    }
                }
            }.build()
            controller?.trackSelectionParameters = newParams
            syncPlaybackUi()
        }
    }

    /** 轨道名称：优先用媒体自带的标签 / 语言，其次编码与 MIME。 */
    private fun trackLabel(format: Format, order: Int): String {
        val named = listOfNotNull(
            format.label?.takeIf { it.isNotBlank() },
            format.language?.takeIf { it.isNotBlank() && it != "und" },
        ).distinct()
        if (named.isNotEmpty()) return named.joinToString(" · ")
        return format.codecs?.substringBefore('.')?.takeIf { it.isNotBlank() }
            ?: format.sampleMimeType?.takeIf { it.isNotBlank() }
            ?: getString(R.string.track_fallback, order)
    }

    private val mediaChangeObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            mainHandler.removeCallbacks(debouncedScanRunnable)
            mainHandler.postDelayed(debouncedScanRunnable, MEDIA_CHANGE_DEBOUNCE_MS)
        }
    }
    private val debouncedScanRunnable = Runnable { startScan(silent = true) }

    /** 扫描任务归应用级协调器所有；界面只持有等待用的 Job 引用或提交请求。 */
    private fun startScan(silent: Boolean): Job {
        if (!hasStoragePermission()) {
            // 没有权限时不要进入“扫描中”状态：协调器会在权限检查处直接返回，
            // 若这里先置为扫描中，界面将收不到任何终态而一直转圈。
            setScanUi(active = false)
            return scans.startScan(silent)
        }
        setScanUi(active = true, manual = !silent)
        return scans.startScan(silent)
    }

    private fun cancelScans() = scans.cancelScans()

    private fun setScanUi(active: Boolean, manual: Boolean = false) {
        scanInProgress = active
        val page = binding.libraryPage
        if (active) {
            page.btnScan.text = if (manual) getString(R.string.scanning) else getString(R.string.scan_local)
            page.btnScan.isEnabled = !manual
            page.libProgress.visibility = if (manual || playlist.isNotEmpty()) View.VISIBLE else View.GONE
            if (manual && playlist.isEmpty()) refreshLibraryChrome()
        } else {
            page.btnScan.text = getString(R.string.scan_local)
            page.btnScan.isEnabled = true
            page.btnScan.alpha = 1f
            page.libProgress.visibility = View.GONE
            refreshLibraryChrome()
        }
    }

    /** 渲染扫描终态并同步列表/队列；扫描本身已由协调器写入仓库。 */
    private fun handleScanOutcome(outcome: ScanOutcome) {
        setScanUi(active = false)
        when (outcome) {
            is ScanOutcome.Failed -> {
                if (!outcome.silent) {
                    showBanner(
                        text = getString(R.string.toast_scan_failed),
                        kind = BannerKind.ERROR,
                        durationMs = SCAN_NOTICE_HIDE_MS,
                        actionLabel = getString(R.string.action_retry),
                        onAction = {
                            if (hasStoragePermission()) startScan(silent = false) else requestStoragePermission()
                        },
                    )
                }
            }

            is ScanOutcome.Finished -> {
                val result = outcome.result
                if (!outcome.changed) {
                    if (!outcome.silent) {
                        // 结果内联到扫描按钮，避免为「没有变化」再弹一条提示
                        flashButton(binding.libraryPage.btnScan, restoreScanButton, R.string.scan_no_new_media)
                    }
                    refreshLibraryChrome()
                    return
                }
                if (result.removedCount > 0) syncAdapterPlayingState()
                renderPlaylist(result.playlist)
                // 空列表也交由 rebuildQueueIfNeeded 处理
                controller?.let(::rebuildQueueAndClearPending)
                if (outcome.silent) {
                    // 静默扫描也导入新文件，但不打断操作：只在列表顶部给轻提示
                    if (result.addedCount > 0) {
                        showScanNotice(
                            getString(R.string.toast_scan_added_silent, result.addedCount)
                        )
                    }
                } else {
                    // 扫描结果统一走列表顶部内联提示，合并成一条，不再弹底部提示
                    val parts = mutableListOf<String>()
                    if (result.removedCount > 0) {
                        parts.add(getString(R.string.toast_scan_removed, result.removedCount))
                    }
                    if (result.addedCount > 0) {
                        parts.add(getString(R.string.toast_scan_added, result.addedCount))
                    }
                    if (parts.isNotEmpty()) showScanNotice(parts.joinToString("，"))
                }
                refreshLibraryChrome()
            }
        }
    }

    /** 按钮短暂显示状态文案，随后恢复到原本文案。 */
    private fun flashButton(button: TextView, restore: Runnable, @StringRes resId: Int) {
        button.setText(resId)
        mainHandler.removeCallbacks(restore)
        mainHandler.postDelayed(restore, INLINE_STATE_MS)
    }

    /** 全屏沉浸时选择面板不弹底部提示。 */
    private val isImmersiveSelection: Boolean
        get() = surfaceController.isFullscreen && !surfaceController.isInPipMode

    private enum class BannerKind { INFO, ERROR }

    private val hideScanNoticeRunnable = Runnable { hideBanner() }

    private fun showBanner(
        text: CharSequence,
        kind: BannerKind = BannerKind.INFO,
        durationMs: Long = SCAN_NOTICE_HIDE_MS,
        actionLabel: CharSequence? = null,
        onAction: (() -> Unit)? = null,
    ) {
        val page = binding.libraryPage
        val isError = kind == BannerKind.ERROR
        page.libBanner.visibility = View.VISIBLE
        page.libBanner.setBackgroundResource(if (isError) R.drawable.bg_banner_error else R.drawable.bg_banner)
        page.bannerText.text = text
        page.bannerText.setTextColor(
            ContextCompat.getColor(this, if (isError) R.color.on_error_container else R.color.text_primary)
        )
        page.bannerIcon.setImageResource(
            if (isError) R.drawable.ic_alert else R.drawable.ic_info
        )
        page.bannerIcon.imageTintList = ColorStateList.valueOf(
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
    private fun showScanNotice(text: CharSequence, durationMs: Long = SCAN_NOTICE_HIDE_MS) {
        showBanner(text, BannerKind.INFO, durationMs)
    }

    private fun hideScanNotice() {
        hideBanner()
    }

    private fun hideBanner() {
        mainHandler.removeCallbacks(hideScanNoticeRunnable)
        binding.libraryPage.libBanner.visibility = View.GONE
    }

    private fun confirmResetLocalData() {
        showConfirmDialog(
            title = getString(R.string.reset_local_data),
            message = getString(R.string.reset_data_message),
            positive = getString(R.string.reset_data_confirm),
            negative = getString(R.string.cancel),
            destructive = true,
        ) { resetLocalData() }
    }

    private fun resetLocalData() {
        // 取消扫描，避免旧扫描结果回填新库
        cancelScans()
        // 批量删除的排队项随本地数据重置一并作废
        queuedFileDeletes.clear()
        queuedFileDeleteRunning = false
        pendingDeleteCompletion = null
        pendingFileDeleteUri = null
        pendingBatchDeleteUris = null
        pendingBatchDeleteRemainderUris = null
        // 待撤销的删除随重置一并作废
        deleteHint?.dismiss()
        pendingDeletion = null
        hideScanNotice()
        exitSelection()
        setScanUi(active = false)
        // 重置事务期间先收起本地渲染列表，避免用户继续点播旧队列。
        playlistLoaded = false
        renderPlaylist(emptyList())
        lifecycleScope.launch {
            // 重置事务在应用级协调器中完成：停播/禁写 → 重建数据库 → 恢复落盘。
            val ok = libraryReset.reset(this@MainActivity)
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
            libraryLoading = false
            libraryLoadFailed = false
            renderPlaylist(repository.getPlaylist())
            snackSuccess(R.string.reset_data_done)
            if (hasStoragePermission()) {
                startScan(silent = false)
            } else {
                requestStoragePermission()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 深浅主题都由 DayNight 资源与 SystemBarStyle.auto 跟随；insets 由 PlayerSurfaceController 消费。
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        savedInstanceState?.let { state ->
            currentTab = runCatching { AppTab.valueOf(state.getString(KEY_STATE_TAB, AppTab.MEDIA.name)) }
                .getOrDefault(AppTab.MEDIA)
            lastContentTab = runCatching { AppTab.valueOf(state.getString(KEY_STATE_LAST_CONTENT, AppTab.MEDIA.name)) }
                .getOrDefault(AppTab.MEDIA)
                .takeIf { it != AppTab.PLAY } ?: AppTab.MEDIA
            libraryFilter = runCatching { MediaFilter.valueOf(state.getString(KEY_STATE_FILTER, MediaFilter.ALL.name)) }
                .getOrDefault(MediaFilter.ALL)
        }
        // 仅在界面可见时收集提示事件；文件缺失登记已在 PlayerService
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    // 这个信号只在仓库重试全部用尽后才发出，不会再有自动重试：
                    // 内存已更新而磁盘未落盘，界面只记录日志，不打扰用户。
                    repository.writeFailures.collect {
                        Log.w(TAG, "本地数据保存失败：重试已用尽，本次变更未落盘")
                    }
                }

                launch {
                    playback.errorEvents.collect { event ->
                        when {
                            // 全部失败：升级为阻断弹窗，引导重新扫描
                            event.exhausted -> showPlaybackAllFailedDialog()
                            // 还能自动跳过：静默处理，不逐条打断
                            event.hasNext -> Unit
                            else -> {
                                val isFileGone = event.errorCode ==
                                    PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
                                val name = event.uri
                                    ?.let { playlist.getOrNull(indexOfUri(it)) }?.name
                                    ?: getString(R.string.unknown_file)
                                val res = if (isFileGone) {
                                    R.string.toast_file_unreadable_last
                                } else {
                                    R.string.toast_playback_error_last
                                }
                                snackMessage(getString(res, name), kind = HintKind.ERROR)
                            }
                        }
                    }
                }

                launch {
                    // errorEvents 在界面不可见时收不到（后台播完失败正是主场景），
                    // 这里订阅会重放当前值的致命失败，回到前台补一次弹窗并消费掉。
                    playback.fatalFailures.collect { event ->
                        if (event != null) {
                            showPlaybackAllFailedDialog()
                            playback.consumeFatalFailure()
                        }
                    }
                }

                launch {
                    // 扫描由应用级协调器执行；界面可见时消费终态并补做列表/队列展示。
                    scans.outcomes.collect { pending ->
                        if (pending == null) return@collect
                        val outcome = scans.consumeOutcome() ?: return@collect
                        handleScanOutcome(outcome)
                    }
                }
            }
        }

        adapter = LibraryAdapter(
            onClick = { uri ->
                if (selectionMode) toggleSelected(uri) else playSelectedMedia(uri)
            },
            onLongClick = { uri -> enterSelection(uri) },
            onMoreClick = { uri, _ -> showItemActions(uri) },
            getProgress = { uri -> displayedProgress(uri) },
        )
        binding.libraryPage.recyclerPlaylist.apply {
            adapter = this@MainActivity.adapter
            layoutManager = LinearLayoutManager(this@MainActivity)
            itemAnimator = DefaultItemAnimator().apply { supportsChangeAnimations = false }
            setHasFixedSize(true)
        }
        ItemTouchHelper(buildSwipeCallback()).attachToRecyclerView(binding.libraryPage.recyclerPlaylist)

        surfaceController = PlayerSurfaceController(this, binding, { controller }, { applyAppChrome() })
        // 退出小窗后按当前页面恢复形态：播放页回舞台，其他页回迷你瓦片，
        // 避免卡片停留在 PiP 的全屏矩形上盖住媒体库。
        surfaceController.restoreAfterPip = {
            if (currentTab == AppTab.PLAY && isVideoNowPlaying()) {
                surfaceController.expandToStage(animated = false)
            } else {
                surfaceController.collapseToMini(animated = false)
            }
        }
        gestures = GestureController(
            activity = this,
            playerView = binding.playerView,
            overlay = binding.playerChrome.gestureOverlay,
            controllerProvider = { controller },
            gesturesActive = { currentTab == AppTab.PLAY && !surfaceController.isInPipMode },
            onSingleTap = { handleSurfaceTap() },
        )
        updateManager = UpdateManager(this) { showUpdateUpToDate() }
        setupShell()
        setupControllerExtras()
        gestures.setup()
        refreshSettingsUi()
        showLibraryLoading()
        applyAppChrome()
        // 启动即为「用影音盒打开」时，先暂存，等控制器与列表就绪后播放
        handleIntent(intent)

        // Android 13+ 需动态申请通知权限（前台服务通知）
        if (Build.VERSION.SDK_INT >= 33) {
            notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (::binding.isInitialized) {
            outState.putString(KEY_STATE_TAB, currentTab.name)
            outState.putString(KEY_STATE_LAST_CONTENT, lastContentTab.name)
            outState.putString(KEY_STATE_FILTER, libraryFilter.name)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    /** 处理外部打开请求（ACTION_VIEW / ACTION_SEND），控制器就绪后再入队播放。 */
    private fun handleIntent(intent: Intent?) {
        val uri = extractPlayableUri(intent) ?: return
        // 新一次外部打开覆盖尚未完成的旧复制任务，避免旧任务实现后抢走播放目标。
        externalImportJob?.cancel()
        externalImportJob = lifecycleScope.launch {
            val importing = showHint(
                getString(R.string.external_file_importing),
                kind = HintKind.INFO,
                persistent = true,
            )
            try {
                val unknownName = getString(R.string.unknown_file)
                val name = withContext(Dispatchers.IO) {
                    val signal = CancellationSignal()
                    val cancellation = currentCoroutineContext()[Job]
                        ?.invokeOnCompletion { if (it != null) signal.cancel() }
                    try {
                        resolveDisplayName(uri, signal) ?: unknownName
                    } finally {
                        cancellation?.dispose()
                    }
                }
                // 来源支持持久化授权，或本身就是已获读取权限的媒体库文件时，直接保存原 URI。
                // 后者避免把库里已有的视频再复制一份，导致列表出现重复条目。
                val canUseOriginal = withContext(Dispatchers.IO) {
                    ExternalMediaStore.takePersistableReadPermission(
                        this@MainActivity,
                        uri,
                        intent?.flags ?: 0,
                    ) || ExternalMediaStore.canPlayDirectly(this@MainActivity, uri)
                }
                if (!currentCoroutineContext().isActive) return@launch
                if (canUseOriginal) {
                    pendingOpenUri = uri
                    pendingOpenName = name
                    openPendingMedia()
                    return@launch
                }
                val localUri = withContext(Dispatchers.IO) {
                    ExternalMediaStore.copyToAppStorage(this@MainActivity, uri, name)
                }
                if (localUri == null) {
                    snackErrorLong(R.string.toast_external_file_copy_failed)
                    return@launch
                }
                pendingOpenUri = localUri
                pendingOpenName = name
                openPendingMedia()
            } finally {
                importing?.dismiss()
            }
        }
    }

    private fun resolveDisplayName(uri: Uri, signal: CancellationSignal? = null): String? {
        val queried = runCatching {
            contentResolver.query(
                uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, signal
            )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
        }.getOrNull()
        return queried?.takeIf { it.isNotBlank() }
            ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
    }

    /** 把外部媒体加入列表与队列并立即播放；控制器未就绪时保留待处理状态。 */
    private fun openPendingMedia() {
        val ctrl = controller ?: return
        if (!playlistLoaded) return
        val uri = pendingOpenUri ?: return
        val name = pendingOpenName ?: getString(R.string.unknown_file)
        pendingOpenUri = null
        pendingOpenName = null

        var index = indexOfUri(uri.toString())
        if (index < 0) {
            // 外部打开的文件也要落到排序位置上，否则新加的条目会一直沉在末尾
            val updated = repository.addPlaylistItem(MediaItemData(uri, name))
            renderPlaylist(updated)
            index = indexOfUri(uri.toString())
        }
        if (index < 0) return
        rebuildQueueIfNeeded(ctrl)
        playback.resetErrorCount()
        ctrl.seekTo(index, 0)
        ctrl.play()
        // 外部打开请求优先于列表点击
        pendingPlayUri = null
        // 已消费外部意图：避免界面重建（如切换字体大小）时重复播放
        val current = intent
        if (current?.action == Intent.ACTION_VIEW || current?.action == Intent.ACTION_SEND) {
            intent = Intent(this, MainActivity::class.java)
        }
    }

    private fun isCurrentController(
        future: ListenableFuture<MediaController>,
        ctrl: MediaController
    ): Boolean = controllerFuture === future && controller === ctrl

    override fun onStart() {
        super.onStart()
        // 全屏状态可能跨后台保留
        if (::surfaceController.isInitialized) surfaceController.onStarted()
        updateManager.registerReceivers()
        updateManager.resumePendingDownload()
        contentResolver.registerContentObserver(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true, mediaChangeObserver
        )
        contentResolver.registerContentObserver(
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, true, mediaChangeObserver
        )
        val sessionToken = SessionToken(this, ComponentName(this, PlayerService::class.java))
        val future = MediaController.Builder(this, sessionToken).buildAsync()
        controllerFuture = future
        future.addListener({

            if (controllerFuture !== future) return@addListener
            val ctrl = try {
                future.get()
            } catch (e: Exception) {
                // 连接失败属于内部异常：记日志并等待下次 onStart 重连，不打断用户
                Log.e(TAG, "连接播放服务失败", e)
                // 播放服务不是媒体库的前置依赖；即便 MediaController 暂时不可用，
                // 也要结束列表加载并允许用户浏览/重试，而不是永久停在骨架屏。
                lifecycleScope.launch { finishLibraryLoadWithoutController() }
                return@addListener
            }
            controller = ctrl
            binding.playerView.player = ctrl
            ctrl.addListener(playerListener)

            syncSpeedLabel()
            syncAdapterPlayingState()
            updateKeepScreenOn()
            updatePipButtonState()
            surfaceController.refreshPipParams()
            lifecycleScope.launch {

                val loaded = repository.awaitLoaded()

                if (!isCurrentController(future, ctrl)) return@launch
                // 后台播放期间定时落盘可能被打断（设备休眠 / 进程被冻结），
                // 回到前台先按播放器实时位置补记一次，别让界面和断点停在旧进度上。
                playback.flushCurrentPosition()
                if (ctrl.isPlaying) scheduleProgressRefresh()
                libraryLoading = false
                libraryLoadFailed = !loaded
                when {

                    // 加载失败：列表区展示错误态与重试入口（见 refreshLibraryState）
                    !loaded -> showBanner(
                        text = getString(R.string.toast_repository_load_failed),
                        kind = BannerKind.ERROR,
                        durationMs = 8_000L,
                    )

                    !playlistLoaded -> {
                        loadPlaylist()
                        playlistLoaded = true
                    }

                    else -> adapter.refreshAllProgress()
                }

                if (!isCurrentController(future, ctrl)) return@launch
                // 先把列表显示出来并建立队列，扫描在后台继续
                renderPlaylist(repository.getPlaylist())
                rebuildQueueAndClearPending(ctrl)
                restoreLastPlayed()
                // 外部打开请求优先于「恢复上次播放」
                openPendingMedia()
                // 补播控制器就绪前点选的条目，避免与启动扫描/重连互相打断
                playPendingSelection()

                startScan(silent = true).join()

                if (!isCurrentController(future, ctrl)) return@launch
                // 仅处理当前项被删除后重新定位上次播放项
                restoreLastPlayed()
                syncPlaybackUi()
                alignSurfaceForNowPlaying(animated = false)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    /** 控制器连接失败时独立完成媒体库装载，后续 onStart 仍会重试播放服务。 */
    private suspend fun finishLibraryLoadWithoutController() {
        val loaded = repository.awaitLoaded()
        if (isFinishing || isDestroyed) return
        libraryLoading = false
        libraryLoadFailed = !loaded
        if (loaded) {
            if (!playlistLoaded) {
                loadPlaylist()
                playlistLoaded = true
            }
            renderPlaylist(repository.getPlaylist())
        } else {
            showBanner(
                text = getString(R.string.toast_repository_load_failed),
                kind = BannerKind.ERROR,
                durationMs = 8_000L,
            )
        }
        refreshLibraryChrome()
    }

    override fun onStop() {
        updateManager.unregisterReceivers()
        // 退到后台即放弃未执行的点击，下次进入不自动补播
        pendingPlayUri = null
        contentResolver.unregisterContentObserver(mediaChangeObserver)
        mainHandler.removeCallbacks(debouncedScanRunnable)
        cancelProgressRefresh()
        deleteHint?.dismiss()
        pendingDeletion?.let(::commitPendingDeletion)
        batchDeleteHint?.dismiss()
        pendingBatchRemoval?.let(::commitPendingBatchRemoval)
        mainHandler.removeCallbacks(restoreScanButton)
        restoreScanButton.run()
        hideScanNotice()
        setScanUi(active = false)
        surfaceController.onStopped()
        gestures.cancelPendingHide()
        binding.playerView.player = null
        controller?.removeListener(playerListener)
        controller = null
        controllerFuture?.let { MediaController.releaseFuture(it) }
        controllerFuture = null
        super.onStop()
    }

    override fun onDestroy() {
        // 提示宿主持有 Activity，销毁时移出弱引用表并停掉待执行动画
        clearHintHost()
        cancelProgressRefresh()
        if (::surfaceController.isInitialized) surfaceController.release()
        HintMetrics.extraBottomPx = 0
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        playback.flushCurrentPosition()
    }

    override fun onResume() {
        super.onResume()
        if (::surfaceController.isInitialized) surfaceController.onResumed()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // 播放视频时上滑/按 Home 会自动进入小窗；离开前先收起可能打开的播放队列，
        // 否则 BottomSheetDialog 会作为独立窗口悬浮在 PiP 上。
        controller?.let { ctrl ->
            if (ctrl.isPlaying && ctrl.hasPlayableVideo()) dismissQueueSheet()
        }
        // API 31+ 由 setAutoEnterEnabled 自动进入小窗，低版本在 onUserLeaveHint 处理
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            surfaceController.enterPipWhenPlayingVideo()
        }
    }

    override fun onPictureInPictureModeChanged(
        isInPictureInPictureMode: Boolean,
        newConfig: Configuration
    ) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) dismissQueueSheet()
        surfaceController.onPipModeChanged(isInPictureInPictureMode)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::surfaceController.isInitialized) surfaceController.onConfigurationChanged()
    }

    // ==================== 壳、导航与主题外观 ====================

    private fun setupShell() {
        val page = binding.libraryPage
        binding.navMedia.setOnClickListener { selectTab(AppTab.MEDIA) }
        binding.navPlay.setOnClickListener { selectTab(AppTab.PLAY) }
        binding.navSettings.setOnClickListener { selectTab(AppTab.SETTINGS) }

        page.btnScan.setOnClickListener {
            if (hasStoragePermission()) startScan(silent = false) else requestStoragePermission()
        }
        page.btnSearch.setOnClickListener { openSearch() }
        page.btnSearchBack.setOnClickListener { closeSearch() }
        page.btnSearchClear.setOnClickListener { page.searchInput.setText("") }
        page.searchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (searchActive) onSearchQueryChanged(s?.toString().orEmpty())
            }
        })
        page.searchInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE) {
                hideKeyboard()
                true
            } else {
                false
            }
        }
        page.chipAll.setOnClickListener { setFilter(MediaFilter.ALL) }
        page.chipVideo.setOnClickListener { setFilter(MediaFilter.VIDEO) }
        page.chipAudio.setOnClickListener { setFilter(MediaFilter.AUDIO) }
        page.btnSort.setOnClickListener { showSortSheetUi() }
        page.btnSelectionClose.setOnClickListener { exitSelection() }
        page.btnSelectAll.setOnClickListener { toggleSelectAll() }
        page.stateAction.setOnClickListener { stateActionHandler?.invoke() }
        binding.contextBar.btnDeleteSelected.setOnClickListener { deleteSelectedItems() }
        binding.contextBar.btnExitSelection.setOnClickListener { exitSelection() }

        val settings = binding.settingsPage
        settings.settingTheme.setOnClickListener {
            val current = ThemeController.read(this)
            showThemeSheet(current, immersive = false) { mode ->
                if (mode == current) {
                    refreshSettingsUi()
                } else {
                    ThemeController.set(this, mode)
                    refreshSettingsUi()
                }
            }
        }
        settings.settingBrightness.setOnClickListener {
            gestures.resetBrightnessToSystem()
            refreshSettingsUi()
            snackSuccess(R.string.settings_brightness_reset_done)
        }
        settings.settingReset.setOnClickListener { confirmResetLocalData() }
        settings.settingUpdate.setOnClickListener {
            showUpdateStatus(getString(R.string.settings_update_checking), 5_000L)
            updateManager.checkForUpdate()
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!handleBack()) finish()
            }
        })
    }

    private fun handleBack(): Boolean {
        if (::surfaceController.isInitialized && surfaceController.isFullscreen && !surfaceController.isInPipMode) {
            surfaceController.setFullscreen(false)
            return true
        }
        if (searchActive) {
            closeSearch()
            return true
        }
        if (selectionMode) {
            exitSelection()
            return true
        }
        if (currentTab == AppTab.PLAY) {
            collapseNowPlaying()
            return true
        }
        if (currentTab == AppTab.SETTINGS) {
            selectTab(AppTab.MEDIA)
            return true
        }
        return false
    }

    private fun openAppSettings() {
        try {
            startActivity(
                Intent(
                    android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", packageName, null),
                )
            )
        } catch (_: Exception) {
            // 系统设置页不可用时静默忽略。
        }
    }

    private fun refreshSettingsUi() {
        if (!::binding.isInitialized) return
        val settings = binding.settingsPage
        val mode = ThemeController.read(this)
        settings.tvThemeValue.text = getString(mode.labelRes)
        val brightnessPrefs = getSharedPreferences("gesture_settings", MODE_PRIVATE)
        settings.tvBrightnessValue.text = getString(
            if (brightnessPrefs.contains("manual_brightness")) R.string.settings_brightness_manual
            else R.string.settings_brightness_system
        )
        val version = runCatching {
            packageManager.getPackageInfo(packageName, 0).versionName
        }.getOrNull().orEmpty()
        settings.tvSettingsVersion.text = getString(R.string.settings_version, version)
        settings.tvUpdateSummary.text = getString(R.string.settings_update_summary, version)
    }

    private fun showUpdateStatus(text: String, holdMs: Long = 0L) {
        val settings = binding.settingsPage
        settings.tvUpdateStatus.text = text
        settings.tvUpdateStatus.visibility = View.VISIBLE
        updateStatusResetRunnable?.let { mainHandler.removeCallbacks(it) }
        if (holdMs > 0L) {
            val runnable = Runnable {
                if (::binding.isInitialized) binding.settingsPage.tvUpdateStatus.visibility = View.GONE
            }
            updateStatusResetRunnable = runnable
            mainHandler.postDelayed(runnable, holdMs)
        }
    }

    private fun showUpdateUpToDate() {
        showUpdateStatus(getString(R.string.settings_update_latest), 2_000L)
    }

    // ==================== 页面切换与系统栏避让 ====================

    private fun selectTab(tab: AppTab) {
        if (tab == currentTab) {
            if (tab == AppTab.MEDIA) binding.libraryPage.recyclerPlaylist.scrollToPosition(0)
            return
        }
        val previous = currentTab
        if (tab != AppTab.PLAY) lastContentTab = tab
        currentTab = tab
        applyAppChrome()
        if (tab == AppTab.PLAY) {
            syncPlaybackUi()
            alignSurfaceForNowPlaying(animated = true)
        } else if (previous == AppTab.PLAY) {
            val item = currentMediaItem(controller)
            if (item != null && mediaKindOf(item) == MediaKind.VIDEO) {
                surfaceController.collapseToMini(animated = true)
            } else {
                surfaceController.hideSurface()
            }
        }
    }

    private fun openNowPlaying() {
        if (currentTab == AppTab.PLAY) return
        if (currentTab != AppTab.PLAY) lastContentTab = currentTab
        selectTab(AppTab.PLAY)
    }

    private fun collapseNowPlaying() {
        if (currentTab != AppTab.PLAY || surfaceController.isFullscreen) return
        val target = lastContentTab.takeIf { it != AppTab.PLAY } ?: AppTab.MEDIA
        currentTab = target
        applyAppChrome()
        val item = currentMediaItem(controller)
        if (item != null && mediaKindOf(item) == MediaKind.VIDEO) {
            surfaceController.collapseToMini(animated = true)
        } else {
            surfaceController.hideSurface()
        }
    }

    private fun applyAppChrome() {
        if (!::binding.isInitialized || !::surfaceController.isInitialized) return
        val immersive = surfaceController.isImmersive
        val page = binding.libraryPage
        if (immersive) {
            // 小窗 / 全屏是独立的沉浸窗口：播放队列抽屉必须先收起，避免遮住小窗。
            dismissQueueSheet()
            page.root.visibility = View.GONE
            binding.nowPlayingPage.root.visibility = View.GONE
            binding.settingsPage.root.visibility = View.GONE
            binding.bottomNavigation.visibility = View.GONE
            binding.miniPlayer.root.visibility = View.GONE
            binding.contextBar.root.visibility = View.GONE
            updateHintMetrics()
            return
        }
        page.root.visibility = if (currentTab == AppTab.MEDIA) View.VISIBLE else View.GONE
        binding.nowPlayingPage.root.visibility = if (currentTab == AppTab.PLAY) View.VISIBLE else View.GONE
        binding.settingsPage.root.visibility = if (currentTab == AppTab.SETTINGS) View.VISIBLE else View.GONE
        val navVisible = !searchActive && !selectionMode
        binding.bottomNavigation.visibility = if (navVisible) View.VISIBLE else View.GONE
        binding.contextBar.root.visibility = if (selectionMode && !searchActive) View.VISIBLE else View.GONE
        val hasCurrent = controller?.currentMediaItem != null
        val miniVisible = navVisible && currentTab != AppTab.PLAY && hasCurrent
        binding.miniPlayer.root.visibility = if (miniVisible) View.VISIBLE else View.GONE

        // 迷你栏高度可能因字号缩放而变化：实测优先，未测量时回退到 token。
        val miniH = binding.miniPlayer.root.takeIf { it.height > 0 }?.height ?: 0
        val navHeight = shell.navHeight
        val chromeStack = navHeight +
            if (miniVisible) shell.miniHeightOr(miniH) + shell.miniGap else 0
        page.root.setPadding(
            0, 0, 0,
            shell.contentBottomInset(selectionMode, searchActive, miniVisible, miniH),
        )
        binding.settingsPage.root.setPadding(0, 0, 0, chromeStack)
        binding.nowPlayingPage.root.setPadding(0, 0, 0, navHeight)
        updateNavSelection()
        updateHintMetrics()
    }

    private fun updateNavSelection() {
        fun style(wrap: View, icon: ImageView, label: TextView, active: Boolean) {
            wrap.setBackgroundResource(NavColors.wrapBackground(active))
            val color = NavColors.contentColor(this, active)
            icon.imageTintList = ColorStateList.valueOf(color)
            label.setTextColor(color)
        }
        style(binding.navMediaIconWrap, binding.navMediaIcon, binding.navMediaLabel, currentTab == AppTab.MEDIA)
        style(binding.navPlayIconWrap, binding.navPlayIcon, binding.navPlayLabel, currentTab == AppTab.PLAY)
        style(binding.navSettingsIconWrap, binding.navSettingsIcon, binding.navSettingsLabel, currentTab == AppTab.SETTINGS)
        binding.navMedia.isSelected = currentTab == AppTab.MEDIA
        binding.navPlay.isSelected = currentTab == AppTab.PLAY
        binding.navSettings.isSelected = currentTab == AppTab.SETTINGS
    }

    private fun updateHintMetrics() {
        if (!::binding.isInitialized || !::surfaceController.isInitialized) return
        HintMetrics.extraBottomPx = shell.hintExtraBottom(
            immersive = surfaceController.isImmersive,
            searchActive = searchActive,
            selectionMode = selectionMode,
            miniVisible = binding.miniPlayer.root.isVisible,
            measuredMiniHeight = binding.miniPlayer.root.height,
        )
    }

    // ==================== 媒体库外观、筛选与排序 ====================

    private fun showLibraryLoading() {
        libraryLoading = true
        refreshLibraryChrome()
    }

    /** 本地数据加载失败后的手动重试；成功后恢复列表与播放队列展示。 */
    private fun retryLibraryLoad() {
        if (libraryLoading) return
        libraryLoadFailed = false
        libraryLoading = true
        refreshLibraryChrome()
        lifecycleScope.launch {
            val loaded = repository.awaitLoaded()
            if (isFinishing || isDestroyed) return@launch
            if (!loaded) {
                libraryLoading = false
                libraryLoadFailed = true
                refreshLibraryChrome()
                showBanner(
                    text = getString(R.string.toast_repository_load_failed),
                    kind = BannerKind.ERROR,
                    durationMs = 8_000L,
                )
                return@launch
            }
            libraryLoading = false
            libraryLoadFailed = false
            if (!playlistLoaded) {
                loadPlaylist()
                playlistLoaded = true
            }
            renderPlaylist(repository.getPlaylist())
            controller?.let(::rebuildQueueAndClearPending)
        }
    }

    /**
     * 骨架屏：仅在「首次加载且尚无数据」时显示，避免扫描刷新时列表闪空。
     * 动画用 alpha 呼吸表达「正在进行」；hide 路径由 [startSkeletonPulse] 自循环，
     * show/hide 均在入口 cancel，不残留回调。
     */
    private fun setSkeletonVisible(visible: Boolean) {
        val skeleton = binding.libraryPage.librarySkeleton
        skeleton.animate().cancel()
        if (!visible) {
            skeleton.visibility = View.GONE
            skeleton.alpha = 1f
            return
        }
        skeleton.visibility = View.VISIBLE
        skeleton.alpha = 1f
        startSkeletonPulse(skeleton)
    }

    /** 单轮呼吸结束后续接下一轮，形成循环；调用方已 cancel 前序动画。 */
    private fun startSkeletonPulse(skeleton: View) {
        skeleton.animate()
            .alpha(0.45f)
            .setDuration(900L)
            .setStartDelay(180L)
            .withEndAction {
                skeleton.animate()
                    .alpha(1f)
                    .setDuration(900L)
                    .withEndAction { if (skeleton.isVisible) startSkeletonPulse(skeleton) }
                    .start()
            }
            .start()
    }

    private fun refreshLibraryChrome() {
        if (!::binding.isInitialized || !::adapter.isInitialized) return
        val page = binding.libraryPage
        val mode = repository.getPlaylistOrderMode()
        val sortLabelRes = when (mode) {
            PlaylistOrderMode.DEFAULT -> R.string.sort_default
            PlaylistOrderMode.NAME -> R.string.sort_name
            PlaylistOrderMode.DURATION -> R.string.sort_duration
            PlaylistOrderMode.MANUAL -> R.string.sort_manual
        }
        page.btnSort.text = getString(sortLabelRes)
        val sortActive = mode != PlaylistOrderMode.DEFAULT
        val sortColor = ContextCompat.getColor(
            this,
            if (sortActive) R.color.primary else R.color.text_tertiary,
        )
        page.btnSort.setTextColor(sortColor)
        TextViewCompat.setCompoundDrawableTintList(page.btnSort, ColorStateList.valueOf(sortColor))

        // 筛选 Chip 带计数：让「有多少条」在点击前就能看到
        val videoCount = playlist.count { mediaKindOf(it) == MediaKind.VIDEO }
        val audioCount = playlist.size - videoCount
        styleFilterChip(page.chipAll, libraryFilter == MediaFilter.ALL, playlist.size)
        styleFilterChip(page.chipVideo, libraryFilter == MediaFilter.VIDEO, videoCount)
        styleFilterChip(page.chipAudio, libraryFilter == MediaFilter.AUDIO, audioCount)

        page.tvCount.text = if (playlist.isEmpty()) {
            getString(R.string.library_meta_empty)
        } else {
            getString(
                R.string.library_meta,
                playlist.size,
                playlist.map { it.folderKey }.filter { it.isNotBlank() }.distinct().size,
            )
        }
        refreshLibraryState()
    }

    /**
     * 媒体库筛选 Chip：选中为「实心强调色」表示用户当前选中的容器，
     * 因此文字必须用 on_primary（对实心 primary 5.26:1 / 7.53:1），
     * 不能用 on_primary_container（会掉到 2.03:1 / 1.64:1）。
     */
    private fun styleFilterChip(chip: TextView, selected: Boolean, count: Int) {
        chip.setBackgroundResource(
            if (selected) R.drawable.bg_chip_selected_solid else R.drawable.bg_chip_unselected
        )
        chip.setTextColor(
            ContextCompat.getColor(this, if (selected) R.color.on_primary else R.color.text_secondary)
        )
        val label = when (chip.id) {
            R.id.chip_all -> getString(R.string.filter_all)
            R.id.chip_video -> getString(R.string.filter_video)
            else -> getString(R.string.filter_audio)
        }
        chip.text = if (playlist.isEmpty()) label else "$label  $count"
        chip.contentDescription = if (playlist.isEmpty()) label else "$label，$count 项"
        chip.isSelected = selected
    }

    private fun refreshLibraryState() {
        if (!::binding.isInitialized || !::adapter.isInitialized) return
        val page = binding.libraryPage
        // 首次加载且没有数据：走骨架屏，不走居中转圈 + 插图的空态
        if (libraryLoading && playlist.isEmpty() && adapter.itemCount == 0) {
            page.recyclerPlaylist.visibility = View.INVISIBLE
            page.libraryState.visibility = View.GONE
            setSkeletonVisible(true)
            return
        }
        setSkeletonVisible(false)
        if (libraryLoading) {
            showLibraryState(showProgress = true, title = getString(R.string.loading_library_title))
            return
        }
        if (libraryLoadFailed) {
            showLibraryState(
                iconRes = R.drawable.ic_hint_error,
                iconTint = R.color.error,
                title = getString(R.string.library_load_failed_title),
                body = getString(R.string.library_load_failed_body),
                actionText = getString(R.string.action_retry),
                action = { retryLibraryLoad() },
            )
            return
        }
        if (searchActive) {
            val query = page.searchInput.text?.toString().orEmpty().trim()
            if (query.isEmpty()) {
                showLibraryState(
                    iconRes = R.drawable.ic_search,
                    iconTint = R.color.text_tertiary,
                    title = getString(R.string.search_empty_query),
                )
                return
            }
            val found = playlist.count { mediaMatchesQuery(it, query) }
            if (found == 0) {
                showLibraryState(
                    iconRes = R.drawable.ic_empty_media,
                    title = getString(R.string.search_no_result, query),
                    actionText = getString(R.string.search_clear),
                    action = { page.searchInput.setText("") },
                )
            } else {
                hideLibraryState()
            }
            return
        }
        if (libraryFilter != MediaFilter.ALL && playlist.isNotEmpty()) {
            val count = playlist.count { mediaMatchesFilter(it, libraryFilter) }
            if (count == 0) {
                showLibraryState(
                    iconRes = R.drawable.ic_empty_media,
                    title = getString(
                        if (libraryFilter == MediaFilter.VIDEO) R.string.filter_empty_video else R.string.filter_empty_audio
                    ),
                    actionText = getString(R.string.filter_empty_action),
                    action = { setFilter(MediaFilter.ALL) },
                )
                return
            }
        }
        if (playlist.isEmpty()) {
            when {
                scanInProgress -> showLibraryState(
                    showProgress = true,
                    title = getString(R.string.scanning_loading_title),
                )
                permissionDeniedCount > 0 -> {
                    val permanently = permissionDeniedCount >= 2
                    showLibraryState(
                        iconRes = R.drawable.ic_lock,
                        iconTint = R.color.primary,
                        title = getString(R.string.permission_title),
                        body = getString(if (permanently) R.string.permission_settings_body else R.string.permission_body),
                        actionText = getString(if (permanently) R.string.permission_settings_action else R.string.permission_action),
                        action = { if (permanently) openAppSettings() else requestStoragePermission() },
                    )
                }
                else -> showLibraryState(
                    iconRes = R.drawable.ic_empty_media,
                    title = getString(R.string.empty_library_title),
                    body = getString(R.string.empty_library_body),
                    actionText = getString(R.string.empty_library_action),
                    action = { if (hasStoragePermission()) startScan(silent = false) else requestStoragePermission() },
                )
            }
            return
        }
        hideLibraryState()
    }

    private fun showLibraryState(
        iconRes: Int? = null,
        iconTint: Int? = null,
        showProgress: Boolean = false,
        title: String,
        body: String? = null,
        actionText: String? = null,
        action: (() -> Unit)? = null,
    ) {
        val page = binding.libraryPage
        page.recyclerPlaylist.visibility = View.INVISIBLE
        page.libraryState.visibility = View.VISIBLE
        page.stateProgress.visibility = if (showProgress) View.VISIBLE else View.GONE
        if (iconRes != null && !showProgress) {
            page.stateIcon.visibility = View.VISIBLE
            page.stateIcon.setImageResource(iconRes)
            page.stateIcon.imageTintList = iconTint?.let { ColorStateList.valueOf(ContextCompat.getColor(this, it)) }
        } else {
            page.stateIcon.visibility = View.GONE
        }
        page.stateTitle.text = title
        page.stateTitle.visibility = if (title.isBlank()) View.GONE else View.VISIBLE
        page.stateBody.text = body.orEmpty()
        page.stateBody.visibility = if (body.isNullOrBlank()) View.GONE else View.VISIBLE
        if (!actionText.isNullOrBlank() && action != null) {
            page.stateAction.visibility = View.VISIBLE
            page.stateAction.text = actionText
            stateActionHandler = action
        } else {
            page.stateAction.visibility = View.GONE
            stateActionHandler = null
        }
    }

    private fun hideLibraryState() {
        val page = binding.libraryPage
        page.libraryState.visibility = View.GONE
        page.recyclerPlaylist.visibility = View.VISIBLE
        stateActionHandler = null
    }

    private fun setFilter(filter: MediaFilter) {
        if (libraryFilter == filter) return
        libraryFilter = filter
        adapter.filter = if (searchActive) MediaFilter.ALL else filter
        adapter.submitList(playlist)
        binding.libraryPage.recyclerPlaylist.scrollToPosition(0)
        refreshLibraryChrome()
    }

    private fun showSortSheetUi() {
        val current = repository.getPlaylistOrderMode()
        showSortSheet(current, immersive = false) { selected -> onSortModeSelected(selected) }
    }

    private fun onSortModeSelected(mode: PlaylistOrderMode) {
        val current = repository.getPlaylistOrderMode()
        if (mode == current) return
        if (current == PlaylistOrderMode.MANUAL) {
            showConfirmDialog(
                title = getString(R.string.sort_overwrite_title),
                message = getString(R.string.sort_overwrite_message),
                positive = getString(R.string.sort_overwrite_confirm),
                negative = getString(R.string.cancel),
            ) { applyPlaylistOrder(mode) }
        } else {
            applyPlaylistOrder(mode)
        }
    }

    private fun applyPlaylistOrder(mode: PlaylistOrderMode) {
        // 大列表重排移出主线程；连续切换排序时只让最后一次结果回写界面。
        playlistOrderJob?.cancel()
        playlistOrderJob = lifecycleScope.launch {
            withContext(Dispatchers.Default) {
                repository.setPlaylistOrder(mode)
            }
            if (isFinishing || isDestroyed) return@launch
            // 重排期间可能有扫描/删除落库，回主线程时读取仓库最新权威列表，避免渲染旧快照。
            renderPlaylist(repository.getPlaylist())
            controller?.let(::rebuildQueueIfNeeded)
            refreshLibraryChrome()
            binding.libraryPage.recyclerPlaylist.scrollToPosition(0)
        }
    }

    // ==================== 搜索 ====================

    private fun openSearch() {
        if (searchActive) return
        if (selectionMode) exitSelection()
        searchActive = true
        val page = binding.libraryPage
        page.libHeader.visibility = View.GONE
        page.selectionTopBar.visibility = View.GONE
        page.searchHeader.visibility = View.VISIBLE
        page.btnSearchClear.visibility = View.GONE
        page.searchInput.setText("")
        adapter.query = ""
        adapter.searchMode = true
        adapter.filter = MediaFilter.ALL
        adapter.grouped = false
        adapter.submitList(playlist)
        applyAppChrome()
        refreshLibraryChrome()
        if (surfaceController.mode == PlayerSurfaceController.SurfaceMode.MINI) surfaceController.hideSurface()
        page.searchInput.post {
            if (!searchActive) return@post
            page.searchInput.requestFocus()
            // 请求输入法：showSoftInput(…, SHOW_IMPLICIT) 已弃用，
            // 改用 WindowInsetsController 显式请求 IME，跨版本行为一致。
            WindowCompat.getInsetsController(window, page.searchInput)
                .show(WindowInsetsCompat.Type.ime())
        }
    }

    private fun closeSearch() {
        if (!searchActive) return
        searchActive = false
        hideKeyboard()
        val page = binding.libraryPage
        page.searchInput.setText("")
        page.searchInput.clearFocus()
        page.searchHeader.visibility = View.GONE
        page.libHeader.visibility = View.VISIBLE
        page.btnSearchClear.visibility = View.GONE
        adapter.query = ""
        adapter.searchMode = false
        adapter.filter = libraryFilter
        adapter.grouped = repository.getPlaylistOrderMode() == PlaylistOrderMode.DEFAULT
        adapter.submitList(playlist)
        applyAppChrome()
        refreshLibraryChrome()
        alignSurfaceForNowPlaying(animated = false)
    }

    private fun onSearchQueryChanged(text: String) {
        val page = binding.libraryPage
        page.btnSearchClear.visibility = if (text.isNotEmpty()) View.VISIBLE else View.GONE
        adapter.query = text
        adapter.searchMode = true
        adapter.filter = MediaFilter.ALL
        adapter.grouped = false
        adapter.submitList(playlist)
        refreshLibraryState()
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager
        imm?.hideSoftInputFromWindow(binding.libraryPage.searchInput.windowToken, 0)
    }

    // ==================== 多选与批量删除 ====================

    private fun enterSelection(uri: String? = null) {
        if (currentTab != AppTab.MEDIA) return
        if (searchActive) closeSearch()
        if (!selectionMode) {
            selectionMode = true
            selectedKeys.clear()
            binding.libraryPage.libHeader.visibility = View.GONE
            binding.libraryPage.searchHeader.visibility = View.GONE
            binding.libraryPage.selectionTopBar.visibility = View.VISIBLE
        }
        if (uri != null) selectedKeys.add(mediaKey(uri).value)
        if (uri == null && selectedKeys.isEmpty()) {
            // 空选择只可能来自异常状态，直接退出避免死界面
            exitSelection()
            return
        }
        updateSelectionUi()
        applyAppChrome()
        if (surfaceController.mode == PlayerSurfaceController.SurfaceMode.MINI) surfaceController.hideSurface()
        binding.libraryPage.recyclerPlaylist.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
    }

    private fun exitSelection() {
        if (!selectionMode && selectedKeys.isEmpty()) return
        selectionMode = false
        selectedKeys.clear()
        if (::adapter.isInitialized) adapter.updateSelection(false, emptySet())
        if (::binding.isInitialized) {
            binding.libraryPage.selectionTopBar.visibility = View.GONE
            binding.contextBar.root.visibility = View.GONE
            if (!searchActive) binding.libraryPage.libHeader.visibility = View.VISIBLE
            applyAppChrome()
            refreshLibraryChrome()
            alignSurfaceForNowPlaying(animated = false)
        }
    }

    private fun toggleSelected(uri: String) {
        if (!selectionMode) return
        val key = mediaKey(uri).value
        if (!selectedKeys.remove(key)) selectedKeys.add(key)
        if (selectedKeys.isEmpty()) {
            exitSelection()
        } else {
            updateSelectionUi()
        }
    }

    private fun toggleSelectAll() {
        if (!selectionMode) return
        val visible = adapter.allVisibleKeys()
        if (visible.isEmpty()) return
        if (selectedKeys.containsAll(visible)) selectedKeys.clear() else selectedKeys.addAll(visible)
        if (selectedKeys.isEmpty()) exitSelection() else updateSelectionUi()
    }

    private fun updateSelectionUi() {
        if (!::binding.isInitialized || !::adapter.isInitialized) return
        val page = binding.libraryPage
        val visible = adapter.allVisibleKeys()
        val allSelected = visible.isNotEmpty() && selectedKeys.containsAll(visible)
        page.tvSelectionCount.text = getString(R.string.selection_count, selectedKeys.size)
        page.btnSelectAll.text = getString(if (allSelected) R.string.selection_unselect_all else R.string.selection_all)
        val canDelete = selectedKeys.isNotEmpty()
        binding.contextBar.btnDeleteSelected.isEnabled = canDelete
        binding.contextBar.btnDeleteSelected.alpha = if (canDelete) 1f else 0.4f
        adapter.updateSelection(selectionMode, selectedKeys)
        updateHintMetrics()
    }

    private fun pruneSelection() {
        if (selectedKeys.isEmpty()) return
        val valid = playlist.mapTo(HashSet()) { mediaKey(it.uri).value }
        selectedKeys.retainAll(valid)
        if (selectionMode && selectedKeys.isEmpty()) {
            selectionMode = false
            binding.libraryPage.selectionTopBar.visibility = View.GONE
            binding.contextBar.root.visibility = View.GONE
            if (!searchActive) binding.libraryPage.libHeader.visibility = View.VISIBLE
        }
        if (::adapter.isInitialized) adapter.updateSelection(selectionMode, selectedKeys)
    }

    private fun showItemActions(uri: String) {
        val index = indexOfUri(uri)
        val item = playlist.getOrNull(index) ?: return
        val kind = mediaKindOf(item)
        val progress = displayedProgress(uri)
        val isStore = isMediaStoreMediaUri(uri)
        showItemActionsSheet(
            item = item,
            kind = kind,
            progressMs = progress,
            isMediaStore = isStore,
            immersive = isImmersiveSelection,
            onPlay = { playSelectedMedia(uri) },
            onMultiSelect = { enterSelection(uri) },
            onDelete = { requestDeleteItem(uri) },
        )
    }

    /** 单个条目删除入口：外部来源立即移除并可撤销；媒体库文件先确认再走系统删除。 */
    private fun requestDeleteItem(uri: String) {
        val index = indexOfUri(uri)
        val item = playlist.getOrNull(index) ?: return
        if (!isMediaStoreMediaUri(uri)) {
            removeItemFromPlaylist(index)
            return
        }
        showConfirmDialog(
            title = getString(R.string.delete_file_title),
            message = getString(R.string.delete_file_message, item.name),
            positive = getString(R.string.delete_file_confirm),
            negative = getString(R.string.cancel),
            destructive = true,
        ) {
            indexOfUri(uri).takeIf { it >= 0 }?.let { deleteMediaFile(uri.toUri()) }
        }
    }

    private fun deleteSelectedItems() {
        if (selectedKeys.isEmpty()) return
        val selected = playlist.withIndex().filter { selectedKeys.contains(mediaKey(it.value.uri).value) }
        if (selected.isEmpty()) {
            exitSelection()
            return
        }
        val storeItems = selected.filter { isMediaStoreMediaUri(it.value.uri.toString()) }
        val externalItems = selected.filterNot { isMediaStoreMediaUri(it.value.uri.toString()) }
        val message = when {
            storeItems.isNotEmpty() && externalItems.isNotEmpty() ->
                getString(R.string.selection_delete_message_mixed, storeItems.size, externalItems.size)
            storeItems.isNotEmpty() ->
                getString(R.string.selection_delete_message_device, storeItems.size)
            else ->
                getString(R.string.selection_delete_message_external, externalItems.size)
        }
        showConfirmDialog(
            title = getString(R.string.selection_delete_title),
            message = message,
            positive = getString(R.string.selection_delete_confirm, selected.size),
            negative = getString(R.string.cancel),
            destructive = storeItems.isNotEmpty(),
        ) {
            val storeUris = storeItems.map { it.value.uri }
            val externals = externalItems.map { it.value }
            exitSelection()
            if (externals.isNotEmpty()) removeExternalBatch(externals)
            if (storeUris.isNotEmpty()) deleteMediaFiles(storeUris)
        }
    }

    private fun removeExternalBatch(items: List<MediaItemData>) {
        val indexed = items.mapNotNull { item ->
            val idx = indexOfUri(item.uri.toString())
            if (idx >= 0) item to idx else null
        }.sortedBy { it.second }
        if (indexed.isEmpty()) return
        deleteHint?.dismiss()
        pendingDeletion?.let(::commitPendingDeletion)
        batchDeleteHint?.dismiss()
        pendingBatchRemoval?.let(::commitPendingBatchRemoval)
        val updated = repository.removePlaylistItems(indexed.map { it.first.uri.toString() })
        renderPlaylist(updated)
        controller?.let(::rebuildQueueAndClearPending)
        val pending = PendingBatchRemoval(indexed)
        pendingBatchRemoval = pending
        batchDeleteHint = showHint(
            message = getString(R.string.selection_removed_external, indexed.size),
            long = true,
            kind = HintKind.SUCCESS,
            actionLabel = getString(R.string.undo),
            onAction = { undoBatchRemoval(pending) },
            onDismissed = { commitPendingBatchRemoval(pending) },
        )
    }

    private fun undoBatchRemoval(pending: PendingBatchRemoval) {
        if (pendingBatchRemoval !== pending) return
        pendingBatchRemoval = null
        var updated = repository.getPlaylist()
        for ((first, second) in pending.entries.sortedBy { it.second }) {
            updated = repository.restorePlaylistItem(first, second)
        }
        renderPlaylist(updated)
        controller?.let(::rebuildQueueIfNeeded)
        syncPlaybackUi()
    }

    private fun commitPendingBatchRemoval(pending: PendingBatchRemoval) {
        if (pendingBatchRemoval !== pending) return
        pendingBatchRemoval = null
        batchDeleteHint = null
        playback.dropProgress(pending.entries.map { it.first.uri.toString() })
        discardManagedCopies(pending.entries.map { it.first.uri })
    }

    /** 条目撤销窗口结束后，回收不再被播放列表引用的应用私有副本。 */
    private fun discardManagedCopies(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val referenced = repository.getPlaylist().map { it.uri.toString() }
        val removed = uris.map { it.toString() }
        val appContext = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            // 条目移除后归还持久读授权，避免长期累计耗尽系统配额。
            ExternalMediaStore.releaseUnreferencedPersistedPermissions(
                appContext,
                removed,
                referenced,
            )
            uris.forEach {
                ExternalMediaStore.deleteManagedCopyIfUnreferenced(appContext, it, referenced)
            }
        }
    }

    private fun deleteMediaFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pendingBatchDeleteRemainderUris = null
            requestSystemDeleteBatch(uris)
        } else {
            // Android 10 及以下没有批量 IntentSender：逐项排队，等上一项的授权/确认
            // 流程真正结束后再发起下一项；一次性 forEach 会让多个 launcher 互相覆盖，
            // 最终只处理最后一项。
            queuedFileDeletes.addAll(uris)
            runNextQueuedFileDelete()
        }
    }

    private fun requestSystemDeleteBatch(uris: List<Uri>) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R || uris.isEmpty()) return
        val batch = uris.take(SYSTEM_DELETE_BATCH_SIZE)
        pendingBatchDeleteUris = batch
        pendingBatchDeleteRemainderUris = uris.drop(batch.size).ifEmpty { null }
        pendingFileDeleteUri = null
        try {
            val sender = MediaStore.createDeleteRequest(contentResolver, batch).intentSender
            fileDeleteLauncher.launch(IntentSenderRequest.Builder(sender).build())
        } catch (e: Exception) {
            Log.e(TAG, "无法发起批量系统删除请求", e)
            pendingBatchDeleteUris = null
            pendingBatchDeleteRemainderUris = null
            snackErrorLong(R.string.batch_delete_failed)
        }
    }

    private fun requestNextSystemDeleteBatch() {
        val remainder = pendingBatchDeleteRemainderUris ?: return
        pendingBatchDeleteRemainderUris = null
        requestSystemDeleteBatch(remainder)
    }

    private fun runNextQueuedFileDelete() {
        if (queuedFileDeleteRunning) return
        val next = queuedFileDeletes.pollFirst() ?: return
        queuedFileDeleteRunning = true
        deleteMediaFile(next) {
            queuedFileDeleteRunning = false
            runNextQueuedFileDelete()
        }
    }

    private fun onBatchFilesDeleted(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val strings = uris.map { it.toString() }
        playback.dropProgress(strings)
        val updated = repository.removePlaylistItems(strings)
        renderPlaylist(updated)
        controller?.let(::rebuildQueueAndClearPending)
        discardManagedCopies(uris)
        snackMessage(getString(R.string.selection_deleted, uris.size), kind = HintKind.SUCCESS)
    }

    private fun buildSwipeCallback(): ItemTouchHelper.Callback {
        val density = resources.displayMetrics.density
        fun dp(v: Float): Int = (v * density + 0.5f).toInt()
        val bgColor = ContextCompat.getColor(this, R.color.error_container)
        val fgColor = ContextCompat.getColor(this, R.color.on_error_container)
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bgColor }
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fgColor
            // 用 applyDimension 换算 sp→px：Android 14 起 scaledDensity 不再可靠地反映应用字号
            textSize = TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_SP, 14f, resources.displayMetrics,
            )
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        val deleteLabel = getString(R.string.delete)
        return object : ItemTouchHelper.SimpleCallback(0, ItemTouchHelper.LEFT) {
            override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
                if (viewHolder !is LibraryAdapter.MediaVH) return 0
                if (selectionMode || searchActive) return 0
                return makeMovementFlags(0, ItemTouchHelper.LEFT)
            }

            override fun isItemViewSwipeEnabled(): Boolean =
                !selectionMode && !searchActive && currentTab == AppTab.MEDIA

            override fun onMove(rv: RecyclerView, vh: RecyclerView.ViewHolder, t: RecyclerView.ViewHolder) = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                val pos = viewHolder.bindingAdapterPosition
                if (pos == RecyclerView.NO_POSITION) return
                val item = adapter.mediaAt(pos) ?: return
                val uri = item.uri.toString()
                val recycler = binding.libraryPage.recyclerPlaylist
                // 先让 ItemTouchHelper 完成滑出结算并把行复位，再弹确认；否则条目会停在滑出位置。
                recycler.post { adapter.notifyItemChanged(pos) }
                recycler.postDelayed({ requestDeleteItem(uri) }, 220L)
            }

            override fun onChildDraw(
                c: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean,
            ) {
                val itemView = viewHolder.itemView
                // 仅手指仍按住时绘制滑动背景与位移；松手后由确认对话框接管，行立即复位。
                val visualDx = if (actionState == ItemTouchHelper.ACTION_STATE_SWIPE && !isCurrentlyActive) 0f else dX
                if (visualDx < 0f) {
                    val progress = (abs(visualDx) / dp(96f)).coerceIn(0f, 1f)
                    val rect = RectF(
                        itemView.left.toFloat() + dp(8f),
                        itemView.top.toFloat() + dp(2f),
                        itemView.right.toFloat() - dp(8f),
                        itemView.bottom.toFloat() - dp(2f),
                    )
                    val radius = dp(16f).toFloat()
                    bgPaint.alpha = (255 * progress).toInt().coerceIn(0, 255)
                    c.drawRoundRect(rect, radius, radius, bgPaint)
                    if (progress > 0.25f) {
                        val alpha = ((progress - 0.25f) / 0.75f).coerceIn(0f, 1f)
                        val iconSize = dp(22f)
                        val iconRight = itemView.right - dp(66f)
                        val iconTop = itemView.top + (itemView.height - iconSize) / 2
                        val icon = ContextCompat.getDrawable(this@MainActivity, R.drawable.ic_trash)?.mutate()
                        if (icon != null) {
                            icon.setTint(fgColor)
                            icon.alpha = (255 * alpha).toInt()
                            icon.setBounds(iconRight - iconSize, iconTop, iconRight, iconTop + iconSize)
                            icon.draw(c)
                        }
                        textPaint.alpha = (255 * alpha).toInt().coerceIn(0, 255)
                        val fm = textPaint.fontMetrics
                        val baseline = itemView.top + itemView.height / 2f - (fm.ascent + fm.descent) / 2f
                        c.drawText(deleteLabel, (iconRight + dp(8f)).toFloat(), baseline, textPaint)
                        textPaint.alpha = 255
                        bgPaint.alpha = 255
                    }
                    bgPaint.alpha = 255
                }
                super.onChildDraw(c, recyclerView, viewHolder, visualDx, dY, actionState, isCurrentlyActive)
            }
        }
    }

    // ==================== 播放界面同步（迷你栏 / 播放页 / 全屏 chrome） ====================

    private fun currentMediaItem(ctrl: MediaController?): MediaItemData? {
        val uri = ctrl?.currentMediaItem?.uriString ?: return null
        return playlist.getOrNull(indexOfUri(uri))
    }

    /** 当前条目是否为可显示视频画面；无当前项按音频处理。 */
    private fun isVideoNowPlaying(): Boolean =
        currentMediaItem(controller)?.let { mediaKindOf(it) == MediaKind.VIDEO } == true

    private fun nextMediaItemFor(ctrl: MediaController): MediaItemData? {
        val idx = ctrl.nextMediaItemIndex
        if (idx == C.INDEX_UNSET || idx !in playlist.indices) return null
        return playlist[idx]
    }

    private fun playbackStateLabel(ctrl: MediaController): String = when {
        ctrl.playbackState == Player.STATE_BUFFERING && ctrl.playWhenReady -> getString(R.string.mini_state_buffering)
        ctrl.playbackState == Player.STATE_ENDED -> getString(R.string.mini_state_ended)
        ctrl.playWhenReady -> getString(R.string.mini_state_playing)
        else -> getString(R.string.mini_state_paused)
    }

    private fun alignSurfaceForNowPlaying(animated: Boolean = true) {
        if (!::surfaceController.isInitialized || surfaceController.isImmersive) return
        val item = currentMediaItem(controller)
        val video = item != null && mediaKindOf(item) == MediaKind.VIDEO
        if (currentTab == AppTab.PLAY && item != null) {
            if (video) {
                when (surfaceController.mode) {
                    PlayerSurfaceController.SurfaceMode.EXPANDED ->
                        if (!surfaceController.animationRunning()) surfaceController.alignToCurrentSurface()
                    PlayerSurfaceController.SurfaceMode.MINI ->
                        surfaceController.expandToStage(animated = animated)
                    else -> surfaceController.expandToStage(animated = false)
                }
            } else {
                surfaceController.hideSurface()
            }
        } else if (video && binding.miniPlayer.root.isVisible) {
            when (surfaceController.mode) {
                PlayerSurfaceController.SurfaceMode.MINI -> Unit
                else -> surfaceController.collapseToMini(animated = false)
            }
        } else if (!surfaceController.isFullscreen && !surfaceController.isInPipMode) {
            surfaceController.hideSurface()
        }
    }

    private fun handleSurfaceTap() {
        if (!::surfaceController.isInitialized) return
        when {
            surfaceController.mode == PlayerSurfaceController.SurfaceMode.MINI -> openNowPlaying()
            surfaceController.isFullscreen && !surfaceController.isInPipMode -> surfaceController.toggleChrome()
            else -> Unit
        }
    }

    /**
     * 工具 Chip：开关语义。方角 8dp + 描边（bg_tool_chip），
     * 与媒体库胶囊筛选 Chip 形成「开关 / 容器」两种形状语义。
     * 选中底 tonal + on_primary_container（9.05:1 / 9.70:1）。
     */
    private fun styleTool(view: TextView, selected: Boolean, @DrawableRes iconRes: Int?) {
        val color = ContextCompat.getColor(this, if (selected) R.color.on_primary_container else R.color.text_secondary)
        view.setBackgroundResource(
            if (selected) R.drawable.bg_tool_chip_selected else R.drawable.bg_tool_chip
        )
        view.setTextColor(color)
        if (iconRes != null) {
            view.setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
            view.compoundDrawablePadding =
                resources.getDimensionPixelSize(R.dimen.space_6)
            TextViewCompat.setCompoundDrawableTintList(view, ColorStateList.valueOf(color))
        }
        view.isSelected = selected
    }

    private fun syncPlaybackUi() {
        if (!::binding.isInitialized || !::adapter.isInitialized || !::surfaceController.isInitialized) return
        val ctrl = controller
        val item = currentMediaItem(ctrl)
        val mini = binding.miniPlayer
        val np = binding.nowPlayingPage
        val chrome = binding.playerChrome

        if (ctrl == null || item == null) {
            if (mini.root.isVisible) applyAppChrome()
            if (currentTab == AppTab.PLAY) {
                np.npEmptyState.visibility = View.VISIBLE
                np.npScroll.visibility = View.GONE
            }
            if (!surfaceController.isImmersive) surfaceController.hideSurface()
            updateHintMetrics()
            return
        }

        val kind = mediaKindOf(item)
        val folderText = if (item.folderKey.isBlank()) getString(R.string.folder_ungrouped) else displayFolderName(item.folderKey)
        val kindLabel = getString(if (kind == MediaKind.VIDEO) R.string.meta_video else R.string.meta_audio)
        np.npEmptyState.visibility = View.GONE
        if (currentTab == AppTab.PLAY) {
            np.npScroll.visibility = View.VISIBLE
            np.npFolder.text = folderText
            np.npTitle.text = item.name
            np.npMeta.text = getString(R.string.media_kind_fmt, folderText, kindLabel)
            np.npVideoStageSlot.visibility = if (kind == MediaKind.VIDEO) View.VISIBLE else View.GONE
            np.npAudioStageOuter.visibility = if (kind == MediaKind.AUDIO) View.VISIBLE else View.GONE
            if (kind == MediaKind.AUDIO) {
                val index = indexOfUri(item.uri.toString()).coerceAtLeast(0)
                np.npAudioWave.setSeed(item.uri.toString() + "|" + item.name)
                np.npAudioGlyph.text = String.format(Locale.US, "%02d", index + 1)
            }
            val showVideoTools = kind == MediaKind.VIDEO
            np.npToolAudio.visibility = if (showVideoTools) View.VISIBLE else View.GONE
            np.npToolRowSecondary.visibility = if (showVideoTools) View.VISIBLE else View.GONE
            np.npToolSubtitle.visibility = if (showVideoTools) View.VISIBLE else View.GONE
            np.npToolPip.visibility = if (showVideoTools) View.VISIBLE else View.GONE
            np.npToolFullscreen.visibility = if (showVideoTools) View.VISIBLE else View.GONE
            np.npQueueBtn.contentDescription = getString(R.string.queue_open_desc, playlist.size)
            val nextItem = nextMediaItemFor(ctrl)
            np.npNextup.visibility = if (nextItem != null) View.VISIBLE else View.GONE
            np.npNextTitle.text = nextItem?.name.orEmpty()
        }

        val ended = ctrl.playbackState == Player.STATE_ENDED
        val showingPause = ctrl.playWhenReady && !ended
        val playIcon = when {
            ended -> R.drawable.ic_replay
            showingPause -> R.drawable.ic_pause
            else -> R.drawable.ic_play
        }
        val playDesc = getString(
            when {
                ended -> R.string.now_replay_desc
                showingPause -> R.string.now_pause_desc
                else -> R.string.now_play_desc
            }
        )
        mini.miniPlayPause.setImageResource(playIcon)
        np.npPlayPause.setImageResource(playIcon)
        chrome.fsPlayPause.setImageResource(playIcon)
        mini.miniPlayPause.contentDescription = playDesc
        np.npPlayPause.contentDescription = playDesc
        chrome.fsPlayPause.contentDescription = playDesc

        mini.miniTitle.text = item.name
        mini.miniAudioTile.visibility = if (kind == MediaKind.AUDIO) View.VISIBLE else View.GONE
        val nextEnabled = nextMediaItemFor(ctrl) != null
        mini.miniNext.isEnabled = nextEnabled
        mini.miniNext.alpha = if (nextEnabled) 1f else 0.4f
        mini.miniNext.imageTintList = ColorStateList.valueOf(
            ContextCompat.getColor(this, if (nextEnabled) R.color.text_primary else R.color.text_disabled)
        )

        // 工具区与全屏 chrome 同步：随机/循环已合并为单一播放模式。
        val speed = ctrl.playbackParameters.speed
        val playbackMode = playbackModeOf(ctrl.shuffleModeEnabled, ctrl.repeatMode)
        // 归一化历史遗留的「随机 + 循环」叠加状态，保证界面显示与实际播放行为一致。
        val playbackConfig = playbackModeConfig(playbackMode)
        if (ctrl.shuffleModeEnabled != playbackConfig.shuffleEnabled) {
            ctrl.shuffleModeEnabled = playbackConfig.shuffleEnabled
        }
        if (ctrl.repeatMode != playbackConfig.repeatMode) {
            ctrl.repeatMode = playbackConfig.repeatMode
        }
        val playbackModeLabel = getString(playbackModeLabelRes(playbackMode))
        val params = ctrl.trackSelectionParameters
        val audioOverride = params.overrides.values.any { it.type == C.TRACK_TYPE_AUDIO }
        val textOverride = params.overrides.values.any { it.type == C.TRACK_TYPE_TEXT } &&
            !params.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        styleTool(np.npToolMode, playbackMode != PlaybackMode.ORDER, playbackModeIconRes(playbackMode))
        np.npToolMode.text = playbackModeLabel
        np.npToolMode.contentDescription = getString(R.string.player_control_mode, playbackModeLabel)
        styleTool(np.npToolSpeed, abs(speed - 1f) > 0.001f, R.drawable.ic_speed)
        styleTool(np.npToolAudio, audioOverride, R.drawable.ic_audio_wave)
        styleTool(np.npToolSubtitle, textOverride, R.drawable.ic_subtitles)
        styleTool(np.npToolPip, false, R.drawable.ic_pip)
        styleTool(np.npToolFullscreen, false, R.drawable.ic_fullscreen)
        syncSpeedLabel()
        updatePipButtonState()

        val mediaAccent = ContextCompat.getColor(this, R.color.media_accent)
        val mediaMuted = ContextCompat.getColor(this, R.color.media_text_muted)
        val mediaTextColor = ContextCompat.getColor(this, R.color.media_text)
        chrome.fsMode.setImageResource(playbackModeIconRes(playbackMode))
        chrome.fsMode.imageTintList = ColorStateList.valueOf(
            if (playbackMode != PlaybackMode.ORDER) mediaAccent else mediaMuted
        )
        chrome.fsMode.contentDescription = getString(R.string.player_control_mode, playbackModeLabel)
        chrome.fsSpeed.setTextColor(if (abs(speed - 1f) > 0.001f) mediaAccent else mediaTextColor)
        chrome.fsAudio.imageTintList = ColorStateList.valueOf(if (audioOverride) mediaAccent else mediaMuted)
        chrome.fsSubtitle.imageTintList = ColorStateList.valueOf(if (textOverride) mediaAccent else mediaMuted)
        val pipEnabled = ctrl.hasPlayableVideo()
        chrome.fsPip.isEnabled = pipEnabled
        chrome.fsPip.alpha = if (pipEnabled) 1f else 0.35f
        chrome.fsAudio.alpha = if (kind == MediaKind.VIDEO) 1f else 0.35f

        val desiredMini = !searchActive && !selectionMode && currentTab != AppTab.PLAY &&
            !surfaceController.isImmersive && ctrl.currentMediaItem != null
        if (mini.root.isVisible != desiredMini) applyAppChrome()
        updatePlaybackProgressOnly(ctrl)
        surfaceController.onPlaybackStateChanged()
        surfaceController.refreshInfoBarContent()
        surfaceController.ensureValidBounds()
        updateHintMetrics()
    }

    private fun updatePlaybackProgressOnly(ctrl: MediaController) {
        if (!::binding.isInitialized) return
        val item = currentMediaItem(ctrl)
        val rawDuration = ctrl.duration
        val duration = when {
            rawDuration != C.TIME_UNSET && rawDuration > 0L -> rawDuration
            item != null && item.duration > 0L -> item.duration
            else -> 0L
        }
        val position = ctrl.currentPosition.coerceAtLeast(0L).let { if (duration > 0L) it.coerceAtMost(duration) else it }
        val buffered = ctrl.bufferedPosition.coerceAtLeast(0L).let { if (duration > 0L) it.coerceAtMost(duration) else it }
        val np = binding.nowPlayingPage
        val mini = binding.miniPlayer
        val chrome = binding.playerChrome
        np.npSeek.setPlaybackState(position, duration, buffered)
        chrome.fsSeek.setPlaybackState(position, duration, buffered)
        if (!np.npSeek.isDragging) {
            np.npElapsed.text = formatTime(position)
            np.npElapsed.setTextColor(ContextCompat.getColor(this, R.color.text_primary))
            np.npTotal.text = if (duration > 0L) getString(R.string.now_position_total, formatTime(duration)) else ""
        }
        if (!chrome.fsSeek.isDragging) {
            chrome.fsPosition.text = formatTime(position)
            // 与 npElapsed 对齐：松手后恢复基色，media_accent 只在拖动中显示目标时间
            chrome.fsPosition.setTextColor(ContextCompat.getColor(this, R.color.media_text))
            chrome.fsDuration.text = if (duration > 0L) formatTime(duration) else "--:--"
        }
        mini.miniProgress.progress = if (duration > 0L) ((position * 1000L) / duration).toInt().coerceIn(0, 1000) else 0
        if (item != null) {
            val label = playbackStateLabel(ctrl)
            mini.miniMeta.text = if (duration > 0L) {
                getString(R.string.mini_meta, label, formatTime(position), formatTime(duration))
            } else {
                label
            }
        }
    }

    private fun seekFromUser(targetMs: Long) {
        val ctrl = controller ?: return
        val clamped = targetMs.coerceAtLeast(0L)
        ctrl.seekTo(clamped)
        updatePlaybackProgressOnly(ctrl)
        adapter.refreshProgress(ctrl.currentMediaItem?.uriString)
    }

    private fun onScrubStateChanged(scrubbing: Boolean) {
        surfaceController.setScrubbing(scrubbing)
        if (!scrubbing) controller?.let { updatePlaybackProgressOnly(it) }
    }

    private fun onScrubTargetChanged(targetMs: Long, fullscreen: Boolean) {
        if (fullscreen) {
            binding.playerChrome.fsPosition.text = formatTime(targetMs)
            binding.playerChrome.fsPosition.setTextColor(ContextCompat.getColor(this, R.color.media_accent))
        } else {
            binding.nowPlayingPage.npElapsed.text = formatTime(targetMs)
            binding.nowPlayingPage.npElapsed.setTextColor(ContextCompat.getColor(this, R.color.primary))
        }
    }

    private fun togglePlayPause() {
        val ctrl = controller ?: return
        if (ctrl.playbackState == Player.STATE_ENDED) {
            ctrl.seekToDefaultPosition(ctrl.currentMediaItemIndex)
            ctrl.play()
        } else if (ctrl.playWhenReady) {
            ctrl.pause()
        } else {
            ctrl.play()
        }
        syncPlaybackUi()
    }

    private fun skipNext() {
        val ctrl = controller ?: return
        if (nextMediaItemFor(ctrl) != null) ctrl.seekToNext()
    }

    private fun skipPrevious() {
        controller?.seekToPrevious()
    }

    /** 打开统一的播放模式抽屉：顺序 / 列表循环 / 单曲循环 / 随机，四态互斥。 */
    private fun openPlaybackModeSheet() {
        val ctrl = controller ?: return
        val current = playbackModeOf(ctrl.shuffleModeEnabled, ctrl.repeatMode)
        showPlaybackModeSheet(
            current = current,
            immersive = isImmersiveSelection,
        ) { mode -> applyPlaybackMode(mode) }
    }

    /** 单一入口应用播放模式：同时设置 shuffle 与 repeat，杜绝两个状态互相叠加。 */
    private fun applyPlaybackMode(mode: PlaybackMode) {
        val ctrl = controller ?: return
        val config = playbackModeConfig(mode)
        ctrl.shuffleModeEnabled = config.shuffleEnabled
        ctrl.repeatMode = config.repeatMode
        syncPlaybackUi()
    }

    private fun playbackModeLabelRes(mode: PlaybackMode): Int = when (mode) {
        PlaybackMode.ORDER -> R.string.repeat_order
        PlaybackMode.REPEAT_ALL -> R.string.repeat_all
        PlaybackMode.REPEAT_ONE -> R.string.repeat_one
        PlaybackMode.SHUFFLE -> R.string.playback_mode_shuffle
    }

    private fun playbackModeIconRes(mode: PlaybackMode): Int =
        if (mode == PlaybackMode.SHUFFLE) R.drawable.ic_shuffle else R.drawable.ic_repeat

    private fun showQueueSheetUi() {
        val ctrl = controller
        // 同时只保留一个队列抽屉；重复点击时先把旧实例收起，避免回调串到旧列表。
        try {
            queueSheet?.dismiss()
        } catch (_: Exception) {
            // 旧队列面板已失效时忽略。
        }
        val dialog = showQueueSheet(
            items = playlist.toList(),
            currentUri = ctrl?.currentMediaItem?.uriString,
            shuffleEnabled = ctrl?.shuffleModeEnabled == true,
            immersive = isImmersiveSelection,
            onPlayItem = { item -> playSelectedMedia(item.uri.toString()) },
            onMoveCommitted = { fromKey, toKey -> onQueueMoveCommitted(fromKey, toKey) },
            onGoLibrary = { selectTab(AppTab.MEDIA) },
        )
        queueSheet = dialog
        dialog.setOnDismissListener {
            if (queueSheet === dialog) queueSheet = null
        }
    }

    /**
     * 主动收起播放队列抽屉。
     *
     * 队列是独立窗口，进入小窗（PiP）后 Activity 会缩小，但抽屉窗口仍可能悬浮遮挡小窗；
     * 因此进入沉浸形态或用户上滑离开前必须显式 dismiss，并清掉引用。
     */
    private fun dismissQueueSheet() {
        try {
            queueSheet?.dismiss()
        } catch (_: Exception) {
            // 忽略收起失败，继续清理引用。
        }
        queueSheet = null
    }

    private fun onQueueMoveCommitted(fromKey: String, toKey: String) {
        // 抽屉持有的是打开时的列表快照；扫描可能在此期间改动列表，按 key 定位才能避免移错条目。
        val updated = repository.movePlaylistItemByKey(fromKey, toKey)
        renderPlaylist(updated)
        controller?.let(::rebuildQueueIfNeeded)
        syncPlaybackUi()
    }

    private fun hasStoragePermission(): Boolean = hasAnyMediaReadAccess(this, includePartial = true)

    private fun requestStoragePermission() {
        if (Build.VERSION.SDK_INT >= 34) {
            storagePermission.launch(
                arrayOf(
                    android.Manifest.permission.READ_MEDIA_VIDEO,
                    android.Manifest.permission.READ_MEDIA_AUDIO,
                    android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
                )
            )
        } else if (Build.VERSION.SDK_INT >= 33) {
            storagePermission.launch(
                arrayOf(
                    android.Manifest.permission.READ_MEDIA_VIDEO,
                    android.Manifest.permission.READ_MEDIA_AUDIO
                )
            )
        } else {
            storagePermission.launch(arrayOf(android.Manifest.permission.READ_EXTERNAL_STORAGE))
        }
    }
}

// 播放：列表渲染、控制器辅助、队列抽屉与外部打开 Intent（MainActivity 的扩展）。
@file:Suppress("TooManyFunctions")
package io.github.niu0506.player.ui

import android.content.ComponentName
import android.content.Intent
import android.provider.MediaStore
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import io.github.niu0506.player.R
import io.github.niu0506.player.data.ExternalMediaStore
import io.github.niu0506.player.data.indexOfMediaUri
import io.github.niu0506.player.domain.PlaylistOrderMode
import io.github.niu0506.player.domain.displayedProgressValue
import io.github.niu0506.player.domain.extractPlayableUri
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.model.mediaKey
import io.github.niu0506.player.playback.PlayerService
import io.github.niu0506.player.playback.uriString
import io.github.niu0506.player.ui.common.HintKind
import io.github.niu0506.player.ui.common.showConfirmDialog
import io.github.niu0506.player.ui.common.snackMessage
import io.github.niu0506.player.ui.nowplaying.showQueueSheet
import io.github.niu0506.player.ui.queue.MediaControllerQueueCommands
import io.github.niu0506.player.ui.queue.QueueBinder
import io.github.niu0506.player.ui.queue.QueueEnvironment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

internal fun MainActivity.submitPlaylist() {
    adapter.submitList(playlist.toList())
}

@OptIn(UnstableApi::class)
internal fun MainActivity.renderPlaylist(snapshot: List<MediaItemData>) {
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
    if (isSurfaceReady && !surfaceController.isImmersive && !surfaceController.animationRunning()) {
        playbackUi.alignSurfaceForNowPlaying(animated = false)
    }
}

/** 全部文件都无法播放：用弹窗给出明确出路，而不是一条转瞬即逝的提示。 */
internal fun MainActivity.showPlaybackAllFailedDialog() {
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

internal fun MainActivity.syncAdapterPlayingState() {
    adapter.setCurrentPlaying(
        controller?.currentMediaItem.uriString,
        controller?.isPlaying == true
    )
    syncPlaybackUi()
}

internal fun MainActivity.updateDurationAt(uri: String, duration: Long) {
    val index = indexOfUri(uri)
    if (index < 0 || playlist[index].duration == duration) return
    val updated = repository.updatePlaylistDuration(playlist[index].uri, duration)
    playlist = updated
    val updatedIndex = indexOfUri(uri)
    if (updatedIndex < 0) return
    // 差分中或列表未同步时退回整表提交，避免被旧结果覆盖
    if (adapter.isDiffing || !adapter.updateItem(playlist[updatedIndex])) submitPlaylist()
}

internal fun MainActivity.indexOfUri(uri: String): Int = indexOfMediaUri(playlist, uri)

/**
 * 列表里显示的进度。
 *
 * 当前条目的实时位置与已落盘完成标记如何取舍见 [displayedProgressValue]。
 */
internal fun MainActivity.displayedProgress(uri: String): Long {
    val stored = repository.getProgress(uri) ?: 0L
    val ctrl = controller ?: return stored
    if (ctrl.currentMediaItem?.uriString?.let(::mediaKey) != mediaKey(uri)) return stored
    val live = ctrl.currentPosition
    if (live <= 0L) return stored
    return displayedProgressValue(stored, live, ctrl.duration)
}

internal fun MainActivity.scheduleProgressRefresh() {
    mainHandler.removeCallbacks(progressRefreshRunnable)
    mainHandler.postDelayed(progressRefreshRunnable, MainActivity.PROGRESS_REFRESH_INTERVAL_MS)
}

internal fun MainActivity.cancelProgressRefresh() {
    mainHandler.removeCallbacks(progressRefreshRunnable)
}

/** 首次加载时直接采用仓库权威列表；加载失败期间的草稿已由仓库合并并重排。 */
internal fun MainActivity.loadPlaylist() {
    playlist = repository.getPlaylist()
    // 旧版本从不删除私有副本；列表加载完成后按引用关系回收历史孤儿文件。
    val referenced = playlist.map { it.uri.toString() }
    val appContext = applicationContext
    lifecycleScope.launch(Dispatchers.IO) {
        ExternalMediaStore.pruneOrphans(appContext, referenced)
    }
}

/** 组装队列绑定器：队列差分与播放定位走协调器，控制器经薄适配接入。 */
internal fun MainActivity.createQueueBinder(): QueueBinder {
    return QueueBinder(
        environment = QueueEnvironmentAdapter(this),
        state = viewModel,
        playback = playback,
        commands = { controller?.let(::MediaControllerQueueCommands) },
        onStateSynced = ::syncAdapterPlayingState,
    )
}

internal fun MainActivity.rebuildQueueAndClearPending(ctrl: MediaController) =
    queueBinder.rebuildQueueAndClearPending(MediaControllerQueueCommands(ctrl))

/** 差分更新队列，避免整体重建导致断音；必要时才整体重建。 */
internal fun MainActivity.rebuildQueueIfNeeded(ctrl: MediaController) =
    queueBinder.rebuildQueueIfNeeded(MediaControllerQueueCommands(ctrl))

/** 列表点击播放；未就绪时由绑定器暂存待播。 */
internal fun MainActivity.playSelectedMedia(uri: String) = queueBinder.playSelectedMedia(uri)

/** 初始化流程结束后补播用户在控制器就绪前点选的条目。 */
internal fun MainActivity.playPendingSelection() = queueBinder.playPendingSelection()

internal fun MainActivity.restoreLastPlayed() = queueBinder.restoreLastPlayed()

/** 处理外部打开请求（ACTION_VIEW / ACTION_SEND），导入与消费由协调器负责。 */
internal fun MainActivity.handleIntent(intent: Intent?) {
    val uri = extractPlayableUri(intent) ?: return
    externalOpen.onIntent(uri, intent?.flags ?: 0)
}

internal fun MainActivity.isCurrentController(
    future: ListenableFuture<MediaController>,
    ctrl: MediaController
): Boolean = controllerFuture === future && controller === ctrl

/** 控制器连接失败时独立完成媒体库装载，后续 onStart 仍会重试播放服务。 */
internal suspend fun MainActivity.finishLibraryLoadWithoutController() {
    val loaded = repository.awaitLoaded()
    if (isFinishing || isDestroyed) return
    libraryChrome.onLoadResult(failed = !loaded)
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

internal fun MainActivity.syncPlaybackUi() {
    // playbackUi 在 onCreate 中晚于 binding/surfaceController 构造，初始化后其余依赖必然就绪。
    if (!isPlaybackUiReady) return
    playbackUi.sync()
}

internal fun MainActivity.showQueueSheetUi() {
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
internal fun MainActivity.dismissQueueSheet() {
    try {
        queueSheet?.dismiss()
    } catch (_: Exception) {
        // 忽略收起失败，继续清理引用。
    }
    queueSheet = null
}

internal fun MainActivity.onQueueMoveCommitted(fromKey: String, toKey: String) {
    // 抽屉持有的是打开时的列表快照；扫描可能在此期间改动列表，按 key 定位才能避免移错条目。
    val updated = repository.movePlaylistItemByKey(fromKey, toKey)
    renderPlaylist(updated)
    controller?.let(::rebuildQueueIfNeeded)
    syncPlaybackUi()
}

/** 队列绑定器读取的列表与播放记录：列表快照留在 Activity，进度与上次播放走仓库。 */
internal class QueueEnvironmentAdapter(private val activity: MainActivity) : QueueEnvironment {
    override fun playlist(): List<MediaItemData> = activity.playlist

    override fun isPlaylistLoaded(): Boolean = activity.playlistLoaded

    override fun progressOf(uri: String): Long? = activity.repository.getProgress(uri)

    override fun lastPlayedUri(): String? = activity.repository.getLastItem()
}

/** 仅在界面可见时收集仓库/播放/扫描事件（由 onCreate 调用）。 */
internal fun MainActivity.collectStateEvents() {
    // 仅在界面可见时收集提示事件；文件缺失登记已在 PlayerService
    lifecycleScope.launch {
        repeatOnLifecycle(Lifecycle.State.STARTED) {
            launch {
                // 这个信号只在仓库重试全部用尽后才发出，不会再有自动重试：
                // 内存已更新而磁盘未落盘，界面只记录日志，不打扰用户。
                repository.writeFailures.collect {
                    Log.w(MainActivity.TAG, "本地数据保存失败：重试已用尽，本次变更未落盘")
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
}

/** 连接播放服务并在就绪后装载列表与队列（由 onStart 调用）。 */
@Suppress("LongMethod", "TooGenericExceptionCaught")
@OptIn(UnstableApi::class)
internal fun MainActivity.connectController() {
    // 全屏状态可能跨后台保留
    if (isSurfaceReady) surfaceController.onStarted()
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
            Log.e(MainActivity.TAG, "连接播放服务失败", e)
            // 播放服务不是媒体库的前置依赖；即便 MediaController 暂时不可用，
            // 也要结束列表加载并允许用户浏览/重试，而不是永久停在骨架屏。
            lifecycleScope.launch { finishLibraryLoadWithoutController() }
            return@addListener
        }
        controller = ctrl
        binding.playerView.player = ctrl
        ctrl.addListener(playerListener)

        playbackUi.syncSpeedLabel()
        syncAdapterPlayingState()
        playbackUi.updateKeepScreenOn()
        playbackUi.updatePipButtonState()
        surfaceController.refreshPipParams()
        lifecycleScope.launch {

            val loaded = repository.awaitLoaded()

            if (!isCurrentController(future, ctrl)) return@launch
            // 后台播放期间定时落盘可能被打断（设备休眠 / 进程被冻结），
            // 回到前台先按播放器实时位置补记一次，别让界面和断点停在旧进度上。
            playback.flushCurrentPosition()
            if (ctrl.isPlaying) scheduleProgressRefresh()
            libraryChrome.onLoadResult(failed = !loaded)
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
            if (playlistLoaded) externalOpen.onPlaylistLoaded()
            externalOpen.onControllerReady()
            // 补播控制器就绪前点选的条目，避免与启动扫描/重连互相打断
            playPendingSelection()

            startScan(silent = true).join()

            if (!isCurrentController(future, ctrl)) return@launch
            // 仅处理当前项被删除后重新定位上次播放项
            restoreLastPlayed()
            syncPlaybackUi()
            playbackUi.alignSurfaceForNowPlaying(animated = false)
        }
    }, ContextCompat.getMainExecutor(this))
}

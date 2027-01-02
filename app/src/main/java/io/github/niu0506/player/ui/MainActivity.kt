package io.github.niu0506.player.ui

import android.content.Intent
import android.content.res.Configuration
import android.database.ContentObserver
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.OptIn
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.common.util.concurrent.ListenableFuture
import io.github.niu0506.player.LibraryResetCoordinator
import io.github.niu0506.player.LibraryScanCoordinator
import io.github.niu0506.player.MediaFilter
import io.github.niu0506.player.MediaItemData
import io.github.niu0506.player.MediaRepository
import io.github.niu0506.player.PlaybackCoordinator
import io.github.niu0506.player.PlayerApp
import io.github.niu0506.player.PlayerService
import io.github.niu0506.player.QueueBinder
import io.github.niu0506.player.R
import io.github.niu0506.player.databinding.ActivityMainBinding
import io.github.niu0506.player.uriString

// 界面入口：服务连接与生命周期；列表、播放、扫描、设置等职责拆在同包 MainActivity*.kt。

/** 单 Activity 入口：承载外壳与生命周期，具体职责由同包 MainActivity*.kt 扩展拆分。 */
@OptIn(UnstableApi::class)
class MainActivity : AppCompatActivity() {
    internal lateinit var binding: ActivityMainBinding
    internal val shell by lazy { ChromeMetrics(this) }
    /** 供扩展函数判断 lateinit 成员是否已初始化。 */
    internal val isAdapterReady: Boolean get() = ::adapter.isInitialized
    internal val isBindingReady: Boolean get() = ::binding.isInitialized
    internal val isSurfaceReady: Boolean get() = ::surfaceController.isInitialized
    internal val isPlaybackUiReady: Boolean get() = ::playbackUi.isInitialized

    internal lateinit var adapter: LibraryAdapter

    internal var controllerFuture: ListenableFuture<MediaController>? = null

    /** 与 [PlayerService] 的连接；onStart 创建、onStop 释放。 */
    internal var controller: MediaController? = null

    internal val viewModel: MainViewModel by viewModels()

    /** ViewModel 中的唯一界面状态（含由仓库流驱动的播放列表快照）。 */
    internal val libraryState: LibraryUiState
        get() = viewModel.uiState.value

    /** 只读派生：播放列表权威来源在仓库，界面只消费其状态流。 */
    internal val playlist: List<MediaItemData>
        get() = libraryState.playlist

    internal var currentTab: AppTab
        get() = libraryState.currentTab
        set(value) = viewModel.updateState { it.copy(currentTab = value) }

    internal var lastContentTab: AppTab
        get() = libraryState.lastContentTab
        set(value) = viewModel.updateState { it.copy(lastContentTab = value) }

    internal var selectionMode: Boolean
        get() = libraryState.selectionMode
        set(value) = viewModel.updateState { it.copy(selectionMode = value) }

    internal val selectedKeys: Set<String>
        get() = libraryState.selectedKeys

    internal var searchActive: Boolean
        get() = libraryState.searchActive
        set(value) = viewModel.updateState { it.copy(searchActive = value) }

    internal var libraryFilter: MediaFilter
        get() = libraryState.libraryFilter
        set(value) = viewModel.updateState { it.copy(libraryFilter = value) }

    internal var scanInProgress: Boolean
        get() = libraryState.scanInProgress
        set(value) = viewModel.updateState { it.copy(scanInProgress = value) }

    internal lateinit var libraryRenderer: LibraryUiRenderer

    internal var playlistLoaded: Boolean
        get() = viewModel.playlistLoaded
        set(value) {
            viewModel.playlistLoaded = value
        }

    /** 控制器重连或启动扫描期间点选的条目；就绪后补播，避免点击被丢弃。 */
    internal var pendingPlayUri: String?
        get() = viewModel.pendingPlayUri
        set(value) {
            viewModel.pendingPlayUri = value
        }

    internal lateinit var updateManager: UpdateManager
    internal lateinit var gestures: GestureController
    internal lateinit var surfaceController: PlayerSurfaceController

    internal val appContainer
        get() = (application as PlayerApp).container

    internal val playback: PlaybackCoordinator
        get() = appContainer.playbackCoordinator

    internal val libraryReset: LibraryResetCoordinator
        get() = appContainer.libraryResetCoordinator

    internal val scans: LibraryScanCoordinator
        get() = appContainer.libraryScanCoordinator

    internal val repository: MediaRepository
        get() = appContainer.playerRepository

    internal companion object {
        private const val MEDIA_CHANGE_DEBOUNCE_MS = 800L

        const val SCAN_NOTICE_HIDE_MS = 4_000L

        /** 按钮内联状态的显示时长。 */
        const val INLINE_STATE_MS = 2_000L

        /** 「播放中」进度文本的刷新间隔，与播放器自身的时间刷新一致。 */
        const val PROGRESS_REFRESH_INTERVAL_MS = 1_000L

        private const val KEY_STATE_TAB = "inkglow.tab"
        private const val KEY_STATE_LAST_CONTENT = "inkglow.lastContentTab"
        private const val KEY_STATE_FILTER = "inkglow.filter"

        const val TAG = "MainActivity"
    }

    internal lateinit var deletionCoordinator: DeletionCoordinator
    internal lateinit var scanFeedback: ScanFeedbackController
    internal lateinit var externalOpen: ExternalOpenCoordinator
    internal lateinit var queueBinder: QueueBinder
    internal lateinit var trackSelection: TrackSelectionController
    internal lateinit var playbackUi: PlaybackUiController
    internal lateinit var libraryChrome: LibraryChromeController
    internal var permissionDeniedCount: Int = 0
    internal var updateStatusResetRunnable: Runnable? = null

    /** 播放列表全部失败时的阻断提示；同时只保留一个。 */
    internal var playbackFailedDialog: AlertDialog? = null

    /** 播放队列底部抽屉；进入小窗/全屏前必须主动收起，避免悬浮窗遮挡或残留。 */
    internal var queueSheet: BottomSheetDialog? = null

    internal val restoreScanButton = Runnable { binding.libraryPage.btnScan.setText(R.string.scan_local) }

    /** 上一次 applyAppChrome 生效的 tab；用于判断是否需要播放页面过渡。 */
    internal var lastAppliedTab: AppTab? = null

    /** 外壳各层的期望可见性：淡出动画的结束回调只认它，避免被打断时误藏。 */
    internal val shellDesiredVisibility = HashMap<View, Boolean>()

    /** 搜索输入防抖：停顿后按输入框当前内容刷新一次（同一实例，便于 removeCallbacks）。 */
    internal val searchDebounceRunnable = Runnable {
        applySearchQuery(binding.libraryPage.searchInput.text?.toString().orEmpty())
    }

    internal val notifPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    internal val storagePermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        if (hasStoragePermission()) {
            permissionDeniedCount = 0
            // 刚获得读取权限：此前失败的缩略图应当重新尝试，而不是永久停在占位图
            MediaThumbnails.invalidate()
            startScan(silent = false)
        } else {
            permissionDeniedCount++
            snackError(R.string.toast_permission_denied)
            refreshLibraryChrome()
        }
    }

    internal val fileDeleteLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        deletionCoordinator.fileDeletion.onSystemDeleteResult(result.resultCode == RESULT_OK)
    }

    internal val mainHandler = Handler(Looper.getMainLooper())

    /** 播放中每秒刷新当前条目的进度文本，让它跟着播放器走。 */
    internal val progressRefreshRunnable = object : Runnable {
        override fun run() {
            val ctrl = controller
            if (ctrl != null && ctrl.isPlaying) {
                adapter.refreshProgress(ctrl.currentMediaItem.uriString)
                playbackUi.updatePlaybackProgressOnly(ctrl)
            }
            mainHandler.postDelayed(this, PROGRESS_REFRESH_INTERVAL_MS)
        }
    }

    internal val playerListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            syncAdapterPlayingState()
            playbackUi.updatePipButtonState()
            surfaceController.refreshInfoBarContent()
            surfaceController.refreshPipParams()
            surfaceController.onMediaItemChanged()
            binding.nowPlayingPage.npScroll.scrollTo(0, 0)
            playbackUi.alignSurfaceForNowPlaying()
            // 断点续播由 PlayerService 完成：界面退后台会释放控制器
        }

        override fun onRenderedFirstFrame() {
            surfaceController.onFirstFrameRendered()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            syncAdapterPlayingState()
            playbackUi.updateKeepScreenOn()
            playbackUi.updatePipButtonState()
            surfaceController.refreshPipParams()
            surfaceController.onPlaybackStateChanged()
            if (!isPlaying) {
                // 服务侧已落盘，这里只刷新界面
                adapter.refreshProgress(controller?.currentMediaItem?.uriString)
                controller?.let { playbackUi.updatePlaybackProgressOnly(it) }
                cancelProgressRefresh()
            } else {
                scheduleProgressRefresh()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            playbackUi.updatePipButtonState()
            surfaceController.onPlaybackStateChanged()
            syncPlaybackUi()
            controller?.let { playbackUi.updatePlaybackProgressOnly(it) }
        }

        override fun onPlaybackParametersChanged(playbackParameters: PlaybackParameters) {
            // 倍速由服务侧持有，重连后同步按钮文案
            syncPlaybackUi()
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            playbackUi.updateKeepScreenOn()
            playbackUi.updatePipButtonState()
            surfaceController.refreshPipParams()
        }

        override fun onTracksChanged(tracks: Tracks) {
            // 视频尺寸要等首帧解码，轨道信息更早可用：据此提前放行小窗
            playbackUi.updatePipButtonState()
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

    internal val mediaChangeObserver = object : ContentObserver(mainHandler) {
        override fun onChange(selfChange: Boolean) {
            mainHandler.removeCallbacks(debouncedScanRunnable)
            mainHandler.postDelayed(debouncedScanRunnable, MEDIA_CHANGE_DEBOUNCE_MS)
        }
    }
    internal val debouncedScanRunnable = Runnable { startScan(silent = true) }

    internal val hideScanNoticeRunnable = Runnable { hideBanner() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 深浅主题都由 DayNight 资源与 SystemBarStyle.auto 跟随；insets 由 PlayerSurfaceController 消费。
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        scanFeedback = createScanFeedback()
        externalOpen = createExternalOpen()
        queueBinder = createQueueBinder()
        trackSelection = TrackSelectionController(
            activity = this,
            controllerProvider = { controller },
            immersive = { isImmersiveSelection },
            onTrackChanged = { syncPlaybackUi() },
        )
        libraryChrome = LibraryChromeController(
            activity = this,
            binding = binding,
            adapterReady = { ::adapter.isInitialized },
            adapterItemCount = { adapter.itemCount },
            playlistProvider = { playlist },
            libraryFilterProvider = { libraryFilter },
            searchActiveProvider = { searchActive },
            scanInProgressProvider = { scanInProgress },
            permissionDeniedCountProvider = { permissionDeniedCount },
            onRetryLoad = ::retryLibraryLoad,
            onSetFilter = ::setFilter,
            onOpenAppSettings = ::openAppSettings,
            onRequestStoragePermission = ::requestStoragePermission,
            onEmptyLibraryAction = {
                scanOrRequestStoragePermission()
            },
        )
        savedInstanceState?.let { state ->
            val tab = runCatching { AppTab.valueOf(state.getString(KEY_STATE_TAB, AppTab.MEDIA.name)) }
                .getOrDefault(AppTab.MEDIA)
            val lastContent = runCatching {
                AppTab.valueOf(state.getString(KEY_STATE_LAST_CONTENT, AppTab.MEDIA.name))
            }.getOrDefault(AppTab.MEDIA).takeIf { it != AppTab.PLAY } ?: AppTab.MEDIA
            val filter = runCatching {
                MediaFilter.valueOf(state.getString(KEY_STATE_FILTER, MediaFilter.ALL.name))
            }.getOrDefault(MediaFilter.ALL)
            viewModel.updateState {
                it.copy(currentTab = tab, lastContentTab = lastContent, libraryFilter = filter)
            }
        }
        collectStateEvents()

        setupUiWiring()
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

    override fun onStart() {
        super.onStart()
        connectController()
    }

    override fun onStop() {
        updateManager.unregisterReceivers()
        // 退到后台即放弃未执行的点击，下次进入不自动补播
        pendingPlayUri = null
        contentResolver.unregisterContentObserver(mediaChangeObserver)
        mainHandler.removeCallbacks(debouncedScanRunnable)
        cancelProgressRefresh()
        if (::deletionCoordinator.isInitialized) deletionCoordinator.settlePending()
        hideScanNotice()
        if (::scanFeedback.isInitialized) scanFeedback.onStopped()
        if (::externalOpen.isInitialized) externalOpen.onStopped()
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
        // 提示宿主挂在 decorView 的 tag 上，销毁时清掉 tag 并停掉待执行动画
        clearHintHost()
        cancelProgressRefresh()
        // 设置页的「检查中/已是最新」内联状态可能带延迟回调，销毁时一并摘掉。
        updateStatusResetRunnable?.let { mainHandler.removeCallbacks(it) }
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
        if (::surfaceController.isInitialized) {
            surfaceController.onConfigurationChanged()
            // 旋转 / 分屏后系统栏图标明暗与底部留白需要按新尺寸重算
            applyAppChrome()
        }
    }
}

// 外壳、页面切换、设置与权限：MainActivity 的扩展。
@file:Suppress("TooManyFunctions")
package io.github.niu0506.player.ui

import android.content.Intent
import android.content.res.ColorStateList
import android.net.Uri
import android.os.Build
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.annotation.OptIn
import androidx.core.view.isVisible
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import io.github.niu0506.player.R
import io.github.niu0506.player.data.hasAnyMediaReadAccess
import io.github.niu0506.player.databinding.ActivityMainBinding
import io.github.niu0506.player.domain.MediaFilter
import io.github.niu0506.player.domain.MediaKind
import io.github.niu0506.player.domain.mediaKindOf
import io.github.niu0506.player.ui.common.HintMetrics
import io.github.niu0506.player.ui.common.NavColors
import io.github.niu0506.player.ui.common.ShapeBackgrounds
import io.github.niu0506.player.ui.common.showThemeSheet
import io.github.niu0506.player.ui.common.snackSuccess
import io.github.niu0506.player.ui.library.LibraryAdapter
import io.github.niu0506.player.ui.library.SwipeDeleteCallback
import io.github.niu0506.player.ui.nowplaying.GESTURE_PREFS_NAME
import io.github.niu0506.player.ui.nowplaying.GestureController
import io.github.niu0506.player.ui.nowplaying.KEY_MANUAL_BRIGHTNESS
import io.github.niu0506.player.ui.nowplaying.PlaybackUiController
import io.github.niu0506.player.ui.nowplaying.PlayerSurfaceController
import io.github.niu0506.player.update.UpdateManager

@Suppress("LongMethod")
internal fun MainActivity.setupShell() {
    val page = binding.libraryPage
    binding.bottomNavigation.background = ShapeBackgrounds.bottomNav(this)
    binding.contextBar.root.background = ShapeBackgrounds.contextBar(this)
    page.btnScan.background = ShapeBackgrounds.tonalPill(this)
    binding.navMedia.setOnClickListener { selectTab(AppTab.MEDIA) }
    binding.navPlay.setOnClickListener { selectTab(AppTab.PLAY) }
    binding.navSettings.setOnClickListener { selectTab(AppTab.SETTINGS) }

    page.btnScan.setOnClickListener {
        scanOrRequestStoragePermission()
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
    page.btnSelectionClose.setOnClickListener { exitSelection() }
    page.btnSelectAll.setOnClickListener { toggleSelectAll() }
    page.stateAction.setOnClickListener { libraryChrome.invokeStateAction() }
    binding.contextBar.btnDeleteSelected.setOnClickListener {
        deletionCoordinator.deleteSelectedItems(selectedKeys)
    }
    binding.contextBar.btnExitSelection.setOnClickListener { exitSelection() }

    val settings = binding.settingsPage
    settings.settingGroupTheme.background = ShapeBackgrounds.settingsGroup(this)
    settings.settingGroupBrightness.background = ShapeBackgrounds.settingsGroup(this)
    settings.settingGroupReset.background = ShapeBackgrounds.settingsGroup(this)
    settings.settingGroupUpdate.background = ShapeBackgrounds.settingsGroup(this)
    settings.settingIconTheme.background = ShapeBackgrounds.leadIcon(this)
    settings.settingIconBrightness.background = ShapeBackgrounds.leadIcon(this)
    settings.settingIconReset.background = ShapeBackgrounds.leadIconDanger(this)
    settings.settingIconUpdate.background = ShapeBackgrounds.leadIcon(this)
    settings.settingTheme.setOnClickListener {
        val current = ThemeController.read(this)
        showThemeSheet(current, immersive = false) { mode ->
            if (mode != current) ThemeController.set(this, mode)
            refreshSettingsUi()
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

@OptIn(UnstableApi::class)
internal fun MainActivity.handleBack(): Boolean {
    if (isSurfaceReady && surfaceController.isFullscreen && !surfaceController.isInPipMode) {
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

internal fun MainActivity.openAppSettings() {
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

internal fun MainActivity.refreshSettingsUi() {
    if (!isBindingReady) return
    val settings = binding.settingsPage
    val mode = ThemeController.read(this)
    settings.tvThemeValue.text = getString(mode.labelRes)
    val brightnessPrefs = getSharedPreferences(GESTURE_PREFS_NAME, android.content.Context.MODE_PRIVATE)
    settings.tvBrightnessValue.text = getString(
        if (brightnessPrefs.contains(KEY_MANUAL_BRIGHTNESS)) R.string.settings_brightness_manual
        else R.string.settings_brightness_system
    )
    val version = packageManager.getPackageInfo(packageName, 0).versionName.orEmpty()
    settings.tvSettingsVersion.text = getString(R.string.settings_version, version)
    settings.tvUpdateSummary.text = getString(R.string.settings_update_summary, version)
}

internal fun MainActivity.showUpdateStatus(text: String, holdMs: Long = 0L) {
    val settings = binding.settingsPage
    settings.tvUpdateStatus.text = text
    settings.tvUpdateStatus.visibility = View.VISIBLE
    updateStatusResetRunnable?.let { mainHandler.removeCallbacks(it) }
    if (holdMs > 0L) {
        val runnable = Runnable {
            if (isBindingReady) binding.settingsPage.tvUpdateStatus.visibility = View.GONE
        }
        updateStatusResetRunnable = runnable
        mainHandler.postDelayed(runnable, holdMs)
    }
}

internal fun MainActivity.showUpdateUpToDate() {
    showUpdateStatus(getString(R.string.settings_update_latest), 2_000L)
}

@OptIn(UnstableApi::class)
internal fun MainActivity.selectTab(tab: AppTab) {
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
        playbackUi.alignSurfaceForNowPlaying(animated = true)
    } else if (previous == AppTab.PLAY) {
        collapsePlaybackSurface()
    }
}

internal fun MainActivity.openNowPlaying() {
    if (currentTab == AppTab.PLAY) return
    lastContentTab = currentTab
    selectTab(AppTab.PLAY)
}

@OptIn(UnstableApi::class)
internal fun MainActivity.collapseNowPlaying() {
    if (currentTab != AppTab.PLAY || surfaceController.isFullscreen) return
    val target = lastContentTab.takeIf { it != AppTab.PLAY } ?: AppTab.MEDIA
    currentTab = target
    applyAppChrome()
    collapsePlaybackSurface()
}

/** 离开播放页时按当前媒体类型收起到迷你栏或完全隐藏画面。 */
@OptIn(UnstableApi::class)
private fun MainActivity.collapsePlaybackSurface() {
    val item = playbackUi.currentMediaItem(controller)
    if (item != null && mediaKindOf(item) == MediaKind.VIDEO) {
        surfaceController.collapseToMini(animated = true)
    } else {
        surfaceController.hideSurface()
    }
}

@Suppress("CyclomaticComplexMethod")
internal fun MainActivity.applyAppChrome() {
    if (!isBindingReady || !isSurfaceReady) return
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

internal fun MainActivity.updateNavSelection() {
    fun style(wrap: View, icon: ImageView, label: TextView, active: Boolean) {
        wrap.background = NavColors.wrapBackground(this, active)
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

internal fun MainActivity.updateHintMetrics() {
    if (!isBindingReady || !isSurfaceReady) return
    HintMetrics.extraBottomPx = shell.hintExtraBottom(
        immersive = surfaceController.isImmersive,
        searchActive = searchActive,
        selectionMode = selectionMode,
        miniVisible = binding.miniPlayer.root.isVisible,
        measuredMiniHeight = binding.miniPlayer.root.height,
    )
}

internal fun MainActivity.hasStoragePermission(): Boolean = hasAnyMediaReadAccess(this, includePartial = true)

/** 开始手动扫描；无读取权限时先申请，授权后由 Launcher 回调继续。 */
internal fun MainActivity.scanOrRequestStoragePermission() {
    if (hasStoragePermission()) startScan(silent = false) else requestStoragePermission()
}

internal fun MainActivity.requestStoragePermission() {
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

/** 列表、删除、播放画面、手势与更新管理器的装配（由 onCreate 调用）。 */
@Suppress("LongMethod")
@OptIn(UnstableApi::class)
internal fun MainActivity.setupUiWiring() {
    val activity = this
    adapter = LibraryAdapter(
        onClick = { uri ->
            if (selectionMode) toggleSelected(uri) else playSelectedMedia(uri)
        },
        onLongClick = { uri -> enterSelection(uri) },
        onMoreClick = { uri, _ -> showItemActions(uri) },
        getProgress = { uri -> displayedProgress(uri) },
    )
    binding.libraryPage.recyclerPlaylist.apply {
        adapter = activity.adapter
        layoutManager = LinearLayoutManager(activity)
        itemAnimator = DefaultItemAnimator().apply { supportsChangeAnimations = false }
        setHasFixedSize(true)
    }
    deletionCoordinator = createDeletionCoordinator()
    ItemTouchHelper(
        SwipeDeleteCallback(
            context = this,
            recycler = binding.libraryPage.recyclerPlaylist,
            canSwipe = { !selectionMode && !searchActive && currentTab == AppTab.MEDIA },
            mediaAt = { pos -> adapter.mediaAt(pos) },
            onRowReset = { pos -> adapter.notifyItemChanged(pos) },
            onDeleteRequested = { uri -> deletionCoordinator.requestDeleteItem(uri) },
        )
    ).attachToRecyclerView(binding.libraryPage.recyclerPlaylist)

    surfaceController = PlayerSurfaceController(this, binding, { controller }, { applyAppChrome() })
    playbackUi = PlaybackUiController(
        activity = this,
        binding = binding,
        controllerProvider = { controller },
        playlistProvider = { playlist },
        currentTabProvider = { currentTab },
        searchActiveProvider = { searchActive },
        selectionModeProvider = { selectionMode },
        surface = surfaceController,
        immersive = { isImmersiveSelection },
        trackSelection = { trackSelection },
        onApplyAppChrome = ::applyAppChrome,
        onUpdateHintMetrics = ::updateHintMetrics,
        onRefreshAdapterProgress = { uri -> adapter.refreshProgress(uri) },
        onOpenNowPlaying = ::openNowPlaying,
        onCollapseNowPlaying = ::collapseNowPlaying,
        onSelectMediaTab = { selectTab(AppTab.MEDIA) },
        onShowQueue = ::showQueueSheetUi,
    )
    // 退出小窗后按当前页面恢复形态：播放页回舞台，其他页回迷你瓦片，
    // 避免卡片停留在 PiP 的全屏矩形上盖住媒体库。
    surfaceController.restoreAfterPip = {
        if (currentTab == AppTab.PLAY && playbackUi.isVideoNowPlaying()) {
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
        onSingleTap = { playbackUi.handleSurfaceTap() },
    )
    updateManager = UpdateManager(this) { showUpdateUpToDate() }
    setupShell()
    playbackUi.setupControllerExtras()
    gestures.setup()
    refreshSettingsUi()
    libraryChrome.showLoading()
    applyAppChrome()
    // 启动即为「用影音盒打开」时，先暂存，等控制器与列表就绪后播放
    handleIntent(intent)

    // Android 13+ 需动态申请通知权限（前台服务通知）
    if (Build.VERSION.SDK_INT >= 33) {
        notifPermission.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }
}

/** 播放页、全屏 chrome 与迷你栏的静态背景（原由 layout 的 bg_* drawable 提供）。 */
internal fun ActivityMainBinding.applyPlayerStaticBackgrounds() {
    val activity = root.context
    val np = nowPlayingPage
    np.npVideoStageSlot.background = ShapeBackgrounds.videoStage(activity)
    np.npAudioStageOuter.background = ShapeBackgrounds.audioStageOuter(activity)
    np.npAudioStageOuter.getChildAt(0)?.background = ShapeBackgrounds.audioSigil(activity)
    np.npPlayPause.background = ShapeBackgrounds.playButton(activity)
    np.npNextup.background = ShapeBackgrounds.nextUp(activity)
    val chrome = playerChrome
    chrome.fsTopBar.background = ShapeBackgrounds.mediaScrimTop(activity)
    chrome.fsBottomPanel.background = ShapeBackgrounds.mediaScrimBottom(activity)
    chrome.gestureOverlay.background = ShapeBackgrounds.gestureOverlay(activity)
    chrome.fsPlayPause.background = ShapeBackgrounds.mediaPlayButton(activity)
    val mini = miniPlayer
    mini.root.background = ShapeBackgrounds.miniPlayer(activity)
    mini.miniAudioTile.background = ShapeBackgrounds.audioSigil(activity)
}

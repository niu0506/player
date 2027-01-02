@file:Suppress("TooManyFunctions")
package io.github.niu0506.player.ui

import android.animation.ValueAnimator
import android.content.Intent
import android.content.res.ColorStateList
import android.content.res.Configuration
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
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.util.UnstableApi
import androidx.recyclerview.widget.DefaultItemAnimator
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import io.github.niu0506.player.MediaFilter
import io.github.niu0506.player.MediaKind
import io.github.niu0506.player.R
import io.github.niu0506.player.SettingsStore
import io.github.niu0506.player.ThemeController
import io.github.niu0506.player.databinding.ActivityMainBinding
import io.github.niu0506.player.hasAnyMediaReadAccess
import io.github.niu0506.player.mediaKindOf
import kotlinx.coroutines.launch

// 外壳、页面切换、设置与权限：MainActivity 的扩展。
@Suppress("LongMethod")
internal fun MainActivity.setupShell() {
    val page = binding.libraryPage
    binding.bottomNavigation.background = ShapeBackgrounds.glassNav(this)
    binding.bottomNavigation.elevation = 8f * resources.displayMetrics.density
    binding.contextBar.root.background = ShapeBackgrounds.contextBar(this)
    page.root.background = ShapeBackgrounds.libraryAmbient(this)
    page.btnScan.background = ShapeBackgrounds.glassPillButton(this)
    page.btnScan.setTextColor(ContextCompat.getColor(this, R.color.primary))
    page.btnSearch.background = ShapeBackgrounds.glassRoundButton(this)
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
    val settingsStore = SettingsStore(this)
    lifecycleScope.launch {
        val manual = settingsStore.manualBrightness() != null
        if (isBindingReady) {
            binding.settingsPage.tvBrightnessValue.text = getString(
                if (manual) R.string.settings_brightness_manual else R.string.settings_brightness_system
            )
        }
    }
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
        // 沉浸态必须先把系统栏图标改成浅色：浅色主题下从媒体页进全屏时，
        // 若沿用主题的深色图标，滑出瞬时系统栏会压在近黑画面上完全看不见。
        updateSystemBarIconAppearance()
        applyShellVisibility(animate = false)
        updateHintMetrics()
        return
    }
    // 只有 tab 真正变化时才做过渡；applyAppChrome 会被扫描态、控制器回调高频调用
    val tabChanged = lastAppliedTab != null && lastAppliedTab != currentTab
    lastAppliedTab = currentTab
    applyShellVisibility(animate = tabChanged)

    // 迷你栏高度可能因字号缩放而变化：实测优先，未测量时回退到 token。
    val miniVisible = isMiniVisible()
    val miniH = binding.miniPlayer.root.takeIf { it.height > 0 }?.height ?: 0
    val contentInset = shell.contentBottomInset(selectionMode, searchActive, miniVisible, miniH)
    // 列表不再留出底部内边距：内容可以滚到悬浮导航 / 迷你栏下方，让玻璃层透出内容；
    // 用 RecyclerView 的 paddingBottom + clipToPadding=false 让最后一项能完整滚出来。
    page.root.setPadding(0, 0, 0, 0)
    // 搜索态不消费 IME inset 时，键盘会盖住结果列表底部与空态：把键盘高度让进列表内边距
    val imeBottom = if (searchActive) {
        ViewCompat.getRootWindowInsets(binding.root)
            ?.getInsets(WindowInsetsCompat.Type.ime())?.bottom ?: 0
    } else {
        0
    }
    val listBottom = contentInset + dpPx(16f) + imeBottom
    if (page.recyclerPlaylist.paddingBottom != listBottom) {
        page.recyclerPlaylist.setPadding(
            page.recyclerPlaylist.paddingLeft,
            page.recyclerPlaylist.paddingTop,
            page.recyclerPlaylist.paddingRight,
            listBottom,
        )
    }
    binding.settingsPage.root.setPadding(0, 0, 0, contentInset)
    binding.nowPlayingPage.root.setPadding(0, 0, 0, 0)
    updateSystemBarIconAppearance()
    updateNavSelection(animated = tabChanged)
    updateHintMetrics()
}

/** 播放页是沉浸深色 chrome：隐藏底部导航与迷你栏，由页内收起按钮 / 返回手势离开。 */
private fun MainActivity.isNavVisible(): Boolean =
    !searchActive && !selectionMode && currentTab != AppTab.PLAY

private fun MainActivity.isMiniVisible(): Boolean =
    isNavVisible() && controller?.currentMediaItem != null

/**
 * 外壳显隐：三页、底部导航、上下文栏与迷你栏。
 *
 * [animate] 为 true 时走过渡（页面 220ms 交叉淡入 + 8dp 上移，旧页 120ms 淡出；
 * chrome 180ms 淡入 / 140ms 淡出）。始终按「期望状态」重放并先取消在跑的动画，
 * 淡出的结束回调只认期望状态，中途被打断也不会把该显示的层藏掉。
 */
private fun MainActivity.applyShellVisibility(animate: Boolean) {
    val immersive = surfaceController.isImmersive
    val layers = listOf(
        ShellLayer(binding.libraryPage.root, !immersive && currentTab == AppTab.MEDIA, 8f, PAGE_IN_MS, PAGE_OUT_MS),
        ShellLayer(binding.nowPlayingPage.root, !immersive && currentTab == AppTab.PLAY, 8f, PAGE_IN_MS, PAGE_OUT_MS),
        ShellLayer(binding.settingsPage.root, !immersive && currentTab == AppTab.SETTINGS, 8f, PAGE_IN_MS, PAGE_OUT_MS),
        ShellLayer(binding.bottomNavigation, !immersive && isNavVisible(), 16f, CHROME_IN_MS, CHROME_OUT_MS),
        ShellLayer(binding.contextBar.root, !immersive && selectionMode && !searchActive, 16f, CHROME_IN_MS, CHROME_OUT_MS),
        ShellLayer(binding.miniPlayer.root, !immersive && isMiniVisible(), 16f, CHROME_IN_MS, CHROME_OUT_MS),
    )
    layers.forEach { shellDesiredVisibility[it.view] = it.visible }
    layers.forEach { applyLayerVisibility(it, animate) }
}

/** 外壳的一层：期望可见性、入场上移量与过渡时长。 */
private class ShellLayer(
    val view: View,
    val visible: Boolean,
    val riseDp: Float,
    val inMs: Long,
    val outMs: Long,
)

private fun MainActivity.applyLayerVisibility(layer: ShellLayer, animate: Boolean) {
    val view = layer.view
    // cancel() 会同步触发上一轮的结束回调：期望状态已先写入，不会误藏
    view.animate().cancel()
    if (layer.visible) {
        val needsFadeIn = view.visibility != View.VISIBLE || view.alpha < 1f
        view.visibility = View.VISIBLE
        if (animate && needsFadeIn) {
            view.alpha = 0f
            view.translationY = dpPx(layer.riseDp).toFloat()
            view.animate().alpha(1f).translationY(0f).setDuration(layer.inMs).start()
        } else {
            view.alpha = 1f
            view.translationY = 0f
        }
    } else if (view.isVisible) {
        if (animate) {
            view.animate().alpha(0f).setDuration(layer.outMs).withEndAction {
                if (shellDesiredVisibility[view] == false) {
                    view.visibility = View.GONE
                    view.alpha = 1f
                    view.translationY = 0f
                }
            }.start()
        } else {
            view.visibility = View.GONE
            view.alpha = 1f
            view.translationY = 0f
        }
    }
}

/** 播放页很固定深色 chrome：进入播放页时状态栏 / 导航栏图标改浅色，其余页面跟随主题。 */
private fun MainActivity.updateSystemBarIconAppearance() {
    val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
        Configuration.UI_MODE_NIGHT_YES
    val immersive = isSurfaceReady && surfaceController.isImmersive
    val darkPlayer = currentTab == AppTab.PLAY && !immersive
    // 沉浸态（全屏 / 小窗）画面是近黑底，图标必须浅色
    val lightIcons = night || darkPlayer || immersive
    WindowInsetsControllerCompat(window, binding.root).apply {
        isAppearanceLightStatusBars = !lightIcons
        isAppearanceLightNavigationBars = !lightIcons
    }
}

internal fun MainActivity.updateNavSelection(animated: Boolean = false) {
    fun style(item: View, icon: ImageView, label: TextView, active: Boolean) {
        item.background = NavColors.wrapBackground(this, active)
        val color = NavColors.contentColor(this, active)
        icon.imageTintList = ColorStateList.valueOf(color)
        label.setTextColor(color)
        // 选中胶囊做 150ms 淡入 / 淡出，替代瞬时替换
        val background = item.background
        if (animated && background != null) {
            val from = if (active) 0 else 255
            val to = if (active) 255 else 0
            background.alpha = from
            ValueAnimator.ofInt(from, to).apply {
                duration = NAV_PILL_MS
                addUpdateListener { background.alpha = it.animatedValue as Int }
                start()
            }
        }
    }
    style(binding.navMedia, binding.navMediaIcon, binding.navMediaLabel, currentTab == AppTab.MEDIA)
    style(binding.navPlay, binding.navPlayIcon, binding.navPlayLabel, currentTab == AppTab.PLAY)
    style(binding.navSettings, binding.navSettingsIcon, binding.navSettingsLabel, currentTab == AppTab.SETTINGS)
    binding.navMedia.isSelected = currentTab == AppTab.MEDIA
    binding.navPlay.isSelected = currentTab == AppTab.PLAY
    binding.navSettings.isSelected = currentTab == AppTab.SETTINGS
}

/** 外壳过渡时长。 */
private const val PAGE_IN_MS = 220L
private const val PAGE_OUT_MS = 120L
private const val CHROME_IN_MS = 180L
private const val CHROME_OUT_MS = 140L
private const val NAV_PILL_MS = 150L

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
    libraryRenderer = LibraryUiRenderer(this)
    adapter = LibraryAdapter(
        onClick = { uri ->
            if (selectionMode) {
                toggleSelected(uri)
            } else {
                playSelectedMedia(uri)
                // 点条目直接进播放页，不再先停在媒体库的迷你栏
                if (playlistLoaded) openNowPlaying()
            }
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

    surfaceController = PlayerSurfaceController(
        activity = this,
        binding = binding,
        controllerProvider = { controller },
        onImmersiveChanged = { applyAppChrome() },
        onRootInsetsChanged = { applyAppChrome() },
    )
    playbackUi = PlaybackUiController(
        activity = this,
        binding = binding,
        controllerProvider = { controller },
        playlistProvider = { playlist },
        stateProvider = {
            val state = viewModel.uiState.value
            PlaybackUiState(
                currentTab = state.currentTab,
                searchActive = state.searchActive,
                selectionMode = state.selectionMode,
                immersive = isImmersiveSelection,
            )
        },
        surface = surfaceController,
        trackSelection = { trackSelection },
        events = object : PlaybackUiEvents {
            override fun applyAppChrome() = activity.applyAppChrome()

            override fun updateHintMetrics() = activity.updateHintMetrics()

            override fun refreshAdapterProgress(uri: String?) {
                adapter.refreshProgress(uri)
            }

            override fun openNowPlaying() = activity.openNowPlaying()

            override fun collapseNowPlaying() = activity.collapseNowPlaying()

            override fun selectMediaTab() = selectTab(AppTab.MEDIA)

            override fun showQueue() = showQueueSheetUi()
        },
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
        onSingleTapUndo = { playbackUi.handleSurfaceTapUndo() },
        rippleView = binding.playerChrome.gestureRipple,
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
    np.npAudioStageOuter.background = ShapeBackgrounds.glassDock(activity)
    np.npAudioInner.background = ShapeBackgrounds.glassInnerRow(activity)
    np.npPlayPause.background = ShapeBackgrounds.mediaPlayButton(activity)
    np.npNextup.background = ShapeBackgrounds.glassInnerRow(activity)
    np.npTopBar.background = ShapeBackgrounds.glassTopBar(activity)
    np.npDock.background = ShapeBackgrounds.glassDock(activity)
    np.npScrim.background = ShapeBackgrounds.playerScrim(activity)
    np.npAmbient.background = ShapeBackgrounds.playerAmbientFallback(activity)
    np.npSeekPreview.background = ShapeBackgrounds.glassPreview(activity)
    np.npSeekPreviewThumb.background = ShapeBackgrounds.videoPlaceholder(activity)
    np.npSeek.setMediaPalette(true)
    np.npEmptyAction.background = ShapeBackgrounds.glassPillButton(activity)
    np.npEmptyAction.setTextColor(ContextCompat.getColor(activity, R.color.media_text))
    np.npAudioWave.setBarColor(ContextCompat.getColor(activity, R.color.media_playback))
    val chrome = playerChrome
    chrome.fsTopBar.background = ShapeBackgrounds.mediaScrimTop(activity)
    chrome.fsBottomPanel.background = ShapeBackgrounds.mediaScrimBottom(activity)
    // scrim 之外再给全屏文字加一层 3dp 柔和阴影：纯白画面上仍能读出标题与时间
    val shadowRadius = activity.dpFloat(3f)
    val shadowColor = 0x99000000.toInt()
    listOf(
        chrome.fsTitle,
        chrome.fsClock,
        chrome.fsBattery,
        chrome.fsPosition,
        chrome.fsDuration,
    ).forEach { it.setShadowLayer(shadowRadius, 0f, 0f, shadowColor) }
    chrome.gestureOverlay.background = ShapeBackgrounds.gestureOverlay(activity)
    chrome.fsPlayPause.background = ShapeBackgrounds.mediaPlayButton(activity)
    chrome.fsSeek.setMediaPalette(true)
    chrome.fsSeekPreview.background = ShapeBackgrounds.glassPreview(activity)
    chrome.fsSeekPreviewThumb.background = ShapeBackgrounds.videoPlaceholder(activity)
    val mini = miniPlayer
    mini.root.background = ShapeBackgrounds.glassMiniBar(activity)
    mini.root.elevation = 10f * activity.resources.displayMetrics.density
    mini.miniAudioTile.background = ShapeBackgrounds.audioSigil(activity)
}

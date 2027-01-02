package io.github.niu0506.player.ui

import android.animation.ObjectAnimator
import android.content.res.ColorStateList
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import io.github.niu0506.player.MediaItemData
import io.github.niu0506.player.MediaKind
import io.github.niu0506.player.PlaybackMode
import io.github.niu0506.player.R
import io.github.niu0506.player.databinding.ActivityMainBinding
import io.github.niu0506.player.displayFolderName
import io.github.niu0506.player.formatSpeedLabel
import io.github.niu0506.player.formatTime
import io.github.niu0506.player.indexOfMediaUri
import io.github.niu0506.player.mediaKindOf
import io.github.niu0506.player.nextSpeedOnTap
import io.github.niu0506.player.playbackModeConfig
import io.github.niu0506.player.playbackModeOf
import io.github.niu0506.player.uriString
import java.util.Locale
import kotlin.math.abs

// 播放界面同步：迷你栏、播放页舞台、全屏 chrome 的状态渲染与播放控制动作。

/** 播放界面只读状态快照。 */
internal data class PlaybackUiState(
    val currentTab: AppTab = AppTab.MEDIA,
    val searchActive: Boolean = false,
    val selectionMode: Boolean = false,
    val immersive: Boolean = false,
)

/** 播放界面控制器向外发出的事件；导航与外壳刷新由宿主实现。 */
internal interface PlaybackUiEvents {
    fun applyAppChrome()

    fun updateHintMetrics()

    fun refreshAdapterProgress(uri: String?)

    fun openNowPlaying()

    fun collapseNowPlaying()

    fun selectMediaTab()

    fun showQueue()
}

/** 播放界面控制器：迷你栏、播放页与全屏 chrome 的状态渲染及播放控制动作。 */
@OptIn(UnstableApi::class)
@Suppress("TooManyFunctions", "LongParameterList")
internal class PlaybackUiController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val controllerProvider: () -> MediaController?,
    private val playlistProvider: () -> List<MediaItemData>,
    private val stateProvider: () -> PlaybackUiState,
    private val surface: PlayerSurfaceController,
    private val trackSelection: () -> TrackSelectionController,
    private val events: PlaybackUiEvents,
) {
    private fun uiState(): PlaybackUiState = stateProvider()

    private var miniBreathAnimator: ObjectAnimator? = null

    private val npPreview: SeekPreviewController by lazy {
        val np = binding.nowPlayingPage
        SeekPreviewController(activity, np.root, np.npSeekPreview, np.npSeekPreviewThumb, np.npSeekPreviewTime, np.npSeek)
    }

    private val fsPreview: SeekPreviewController by lazy {
        val chrome = binding.playerChrome
        SeekPreviewController(
            activity,
            chrome.root,
            chrome.fsSeekPreview,
            chrome.fsSeekPreviewThumb,
            chrome.fsSeekPreviewTime,
            chrome.fsSeek,
        )
    }

    fun setupControllerExtras() {
        binding.applyPlayerStaticBackgrounds()
        setupMiniAndNowPlaying()
        setupFullscreenChrome()
    }

    private fun setupMiniAndNowPlaying() {
        val mini = binding.miniPlayer
        // 整条迷你栏可点开播放页；文字区同样可点，让标题成为最自然的命中目标。
        mini.root.setOnClickListener { events.openNowPlaying() }
        mini.miniTextArea.setOnClickListener { events.openNowPlaying() }
        mini.miniPlayPause.setOnClickListener { togglePlayPause() }
        mini.miniNext.setOnClickListener { skipNext() }

        val np = binding.nowPlayingPage
        np.npCollapse.setOnClickListener { events.collapseNowPlaying() }
        // 「接下来播放」行是播放页打开队列的唯一入口（顶栏不再有第二个入口）
        np.npNextup.setOnClickListener { events.showQueue() }
        np.npEmptyAction.setOnClickListener { events.selectMediaTab() }
        np.npPrev.setOnClickListener { skipPrevious() }
        np.npPlayPause.setOnClickListener { togglePlayPause() }
        np.npNext.setOnClickListener { skipNext() }
        np.npToolMode.setOnClickListener { openPlaybackModeSheet() }
        np.npToolSpeed.setOnClickListener { toggleSpeed() }
        np.npToolAudio.setOnClickListener {
            trackSelection().show(C.TRACK_TYPE_AUDIO, R.string.track_select_audio_title)
        }
        np.npToolSubtitle.setOnClickListener {
            trackSelection().show(C.TRACK_TYPE_TEXT, R.string.track_select_subtitle_title)
        }
        np.npToolPip.setOnClickListener { surface.enterPipMode() }
        np.npToolFullscreen.setOnClickListener { surface.setFullscreen(true) }
        np.npSeek.onSeek = { targetMs -> seekFromUser(targetMs) }
        np.npSeek.onScrubStateChanged = { scrubbing -> onScrubStateChanged(scrubbing) }
        np.npSeek.onScrubChanged = { targetMs -> onScrubTargetChanged(targetMs, fullscreen = false) }
        np.npScroll.setOnScrollChangeListener { _, _, _, _, _ -> alignStageOnScroll() }
    }

    /** 播放页滚动时让画面卡重新贴合舞台：仅在非沉浸、舞台展开且无过渡动画时生效。 */
    private fun alignStageOnScroll() {
        if (uiState().currentTab != AppTab.PLAY || surface.isImmersive) return
        if (surface.mode != PlayerSurfaceController.SurfaceMode.EXPANDED) return
        if (surface.animationRunning()) return
        surface.alignToCurrentSurface()
    }

    private fun setupFullscreenChrome() {
        val chrome = binding.playerChrome
        chrome.fsBack.setOnClickListener { surface.setFullscreen(false) }
        chrome.fsPrev.setOnClickListener {
            skipPrevious()
            surface.showChrome()
        }
        chrome.fsPlayPause.setOnClickListener {
            togglePlayPause()
            surface.showChrome()
        }
        chrome.fsNext.setOnClickListener {
            skipNext()
            surface.showChrome()
        }
        chrome.fsMode.setOnClickListener {
            openPlaybackModeSheet()
            surface.showChrome()
        }
        chrome.fsSpeed.setOnClickListener {
            toggleSpeed()
            surface.showChrome()
        }
        chrome.fsAudio.setOnClickListener {
            trackSelection().show(C.TRACK_TYPE_AUDIO, R.string.track_select_audio_title)
            surface.showChrome()
        }
        chrome.fsSubtitle.setOnClickListener {
            trackSelection().show(C.TRACK_TYPE_TEXT, R.string.track_select_subtitle_title)
            surface.showChrome()
        }
        chrome.fsPip.setOnClickListener { surface.enterPipMode() }
        chrome.fsSeek.onSeek = { targetMs -> seekFromUser(targetMs) }
        chrome.fsSeek.onScrubStateChanged = { scrubbing -> onScrubStateChanged(scrubbing) }
        chrome.fsSeek.onScrubChanged = { targetMs -> onScrubTargetChanged(targetMs, fullscreen = true) }
    }

    fun syncSpeedLabel() {
        val speed = controllerProvider()?.playbackParameters?.speed ?: return
        val label = formatSpeedLabel(speed)
        binding.nowPlayingPage.npToolSpeedLabel.text = label
        binding.playerChrome.fsSpeed.text = label
    }

    private fun toggleSpeed() {
        val ctrl = controllerProvider() ?: return
        ctrl.setPlaybackSpeed(nextSpeedOnTap(ctrl.playbackParameters.speed))
        sync()
    }

    fun currentMediaItem(ctrl: MediaController?): MediaItemData? {
        val uri = ctrl?.currentMediaItem.uriString ?: return null
        return playlistProvider().getOrNull(indexOfUri(uri))
    }

    private fun indexOfUri(uri: String): Int = indexOfMediaUri(playlistProvider(), uri)

    fun isVideoNowPlaying(): Boolean =
        currentMediaItem(controllerProvider())?.let { mediaKindOf(it) == MediaKind.VIDEO } == true

    private fun nextMediaItemFor(ctrl: MediaController): MediaItemData? {
        val idx = ctrl.nextMediaItemIndex
        val playlist = playlistProvider()
        if (idx == C.INDEX_UNSET || idx !in playlist.indices) return null
        return playlist[idx]
    }

    private fun playbackStateLabel(ctrl: MediaController): String = when {
        ctrl.playbackState == Player.STATE_BUFFERING && ctrl.playWhenReady ->
            activity.getString(R.string.mini_state_buffering)
        ctrl.playbackState == Player.STATE_ENDED -> activity.getString(R.string.mini_state_ended)
        ctrl.playWhenReady -> activity.getString(R.string.mini_state_playing)
        else -> activity.getString(R.string.mini_state_paused)
    }

    @Suppress("CyclomaticComplexMethod")
    fun alignSurfaceForNowPlaying(animated: Boolean = true) {
        if (surface.isImmersive) return
        val item = currentMediaItem(controllerProvider())
        val video = item != null && mediaKindOf(item) == MediaKind.VIDEO
        if (uiState().currentTab == AppTab.PLAY && item != null) {
            if (video) {
                when (surface.mode) {
                    PlayerSurfaceController.SurfaceMode.EXPANDED ->
                        if (!surface.animationRunning()) surface.alignToCurrentSurface()
                    PlayerSurfaceController.SurfaceMode.MINI ->
                        surface.expandToStage(animated = animated)
                    else -> surface.expandToStage(animated = false)
                }
            } else {
                surface.hideSurface()
            }
        } else if (video && binding.miniPlayer.root.isVisible) {
            when (surface.mode) {
                PlayerSurfaceController.SurfaceMode.MINI -> Unit
                else -> surface.collapseToMini(animated = false)
            }
        } else if (!surface.isFullscreen && !surface.isInPipMode) {
            surface.hideSurface()
        }
    }

    /**
     * 单击画面：迷你态展开播放页；全屏切换控制栏。
     *
     * @return 是否产生了可撤销的显隐切换（双击判定命中时由 [handleSurfaceTapUndo] 撤回）。
     */
    fun handleSurfaceTap(): Boolean = when {
        surface.mode == PlayerSurfaceController.SurfaceMode.MINI -> {
            events.openNowPlaying()
            false
        }
        surface.isFullscreen && !surface.isInPipMode -> {
            surface.toggleChrome()
            true
        }
        else -> false
    }

    /** 撤销刚刚立即执行的单击：只有全屏控制栏的显隐可以原样撤回。 */
    fun handleSurfaceTapUndo() {
        if (surface.isFullscreen && !surface.isInPipMode) surface.toggleChrome()
    }

    /**
     * 工具 Chip：播放页固定深色 chrome 上的玻璃轻 tint（ShapeBackgrounds.glassToolChip）。
     * 图标与文字是容器的两个子视图，整组在胶囊内居中；
     * 未选中文字 media_text，选中文字 media_tool_on_text（青绿深底高对比）。
     */
    private fun styleTool(
        chip: View,
        icon: ImageView,
        label: TextView,
        selected: Boolean,
        @DrawableRes iconRes: Int?,
    ) {
        val color = ContextCompat.getColor(
            activity,
            if (selected) R.color.media_tool_on_text else R.color.media_text,
        )
        chip.background = ShapeBackgrounds.glassToolChip(activity, selected)
        label.setTextColor(color)
        if (iconRes != null) {
            icon.setImageResource(iconRes)
            icon.imageTintList = ColorStateList.valueOf(color)
        }
        chip.isSelected = selected
    }

    fun sync() {
        val ctrl = controllerProvider()
        val item = currentMediaItem(ctrl)
        val mini = binding.miniPlayer
        val np = binding.nowPlayingPage
        if (ctrl == null || item == null) {
            if (mini.root.isVisible) events.applyAppChrome()
            if (uiState().currentTab == AppTab.PLAY) {
                np.npEmptyState.visibility = View.VISIBLE
                np.npScroll.visibility = View.GONE
            }
            if (!surface.isImmersive) surface.hideSurface()
            events.updateHintMetrics()
            return
        }
        val kind = mediaKindOf(item)
        bindNowPlayingStage(ctrl, item, kind)
        bindPlaybackButtons(ctrl, item, kind)
        bindToolsAndChrome(ctrl, kind)
        val desiredMini = !uiState().searchActive && !uiState().selectionMode &&
            uiState().currentTab != AppTab.PLAY && !surface.isImmersive && ctrl.currentMediaItem != null
        if (mini.root.isVisible != desiredMini) events.applyAppChrome()
        updatePlaybackProgressOnly(ctrl)
        surface.onPlaybackStateChanged()
        surface.refreshInfoBarContent()
        surface.ensureValidBounds()
        events.updateHintMetrics()
    }

    private fun bindNowPlayingStage(ctrl: MediaController, item: MediaItemData, kind: MediaKind) {
        val np = binding.nowPlayingPage
        val folderText = if (item.folderKey.isBlank()) {
            activity.getString(R.string.folder_ungrouped)
        } else {
            displayFolderName(item.folderKey)
        }
        val kindLabel = activity.getString(if (kind == MediaKind.VIDEO) R.string.meta_video else R.string.meta_audio)
        np.npEmptyState.visibility = View.GONE
        if (uiState().currentTab != AppTab.PLAY) return
        np.npScroll.visibility = View.VISIBLE
        np.npFolder.text = folderText
        np.npTitle.text = item.name
        np.npMeta.text = activity.getString(R.string.media_kind_fmt, folderText, kindLabel)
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
        // 「接下来播放」行是队列唯一入口：没有下一首时退化为「播放队列 + 共 N 项」，始终可点
        val nextItem = nextMediaItemFor(ctrl)
        np.npNextup.visibility = View.VISIBLE
        np.npNextup.contentDescription = activity.getString(R.string.queue_open_desc, playlistProvider().size)
        np.npNextLabel.text = activity.getString(
            if (nextItem != null) R.string.now_nextup_label else R.string.queue_title
        )
        np.npNextTitle.text = nextItem?.name
            ?: activity.getString(R.string.queue_count, playlistProvider().size)
        updateNowPlayingAmbient(item, kind)
    }

    /** 环境光背景：视频用当前项缩略图放大 + 模糊，音频或无图时显示深色渐变底。 */
    private fun updateNowPlayingAmbient(item: MediaItemData, kind: MediaKind) {
        val ambient = binding.nowPlayingPage.npAmbient
        val uri = item.uri.toString()
        ambient.tag = uri
        if (kind == MediaKind.VIDEO) {
            MediaThumbnails.load(activity, uri) { bitmap ->
                if (bitmap != null && ambient.tag == uri) {
                    ambient.setImageBitmap(bitmap)
                }
            }
        } else {
            ambient.setImageDrawable(null)
        }
        applyAmbientBlur(ambient)
    }

    private fun applyAmbientBlur(view: ImageView) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            view.setRenderEffect(
                RenderEffect.createBlurEffect(AMBIENT_BLUR_RADIUS, AMBIENT_BLUR_RADIUS, Shader.TileMode.CLAMP)
            )
        }
    }

    private fun bindPlaybackButtons(ctrl: MediaController, item: MediaItemData, kind: MediaKind) {
        val mini = binding.miniPlayer
        val np = binding.nowPlayingPage
        val chrome = binding.playerChrome
        val ended = ctrl.playbackState == Player.STATE_ENDED
        val showingPause = ctrl.playWhenReady && !ended
        val playIcon = when {
            ended -> R.drawable.ic_replay
            showingPause -> R.drawable.ic_pause
            else -> R.drawable.ic_play
        }
        val playDesc = activity.getString(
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
            ContextCompat.getColor(activity, if (nextEnabled) R.color.text_primary else R.color.text_disabled)
        )
    }

    private fun bindToolsAndChrome(ctrl: MediaController, kind: MediaKind) {
        val np = binding.nowPlayingPage
        val chrome = binding.playerChrome
        // 工具区与全屏 chrome 同步：随机/循环已合并为单一播放模式。
        val speed = ctrl.playbackParameters.speed
        val playbackMode = playbackModeOf(ctrl.shuffleModeEnabled, ctrl.repeatMode)
        val playbackModeLabel = activity.getString(playbackModeLabelRes(playbackMode))
        val params = ctrl.trackSelectionParameters
        val audioOverride = params.overrides.values.any { it.type == C.TRACK_TYPE_AUDIO }
        val textOverride = params.overrides.values.any { it.type == C.TRACK_TYPE_TEXT } &&
            !params.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        styleTool(
            np.npToolMode,
            np.npToolModeIcon,
            np.npToolModeLabel,
            playbackMode != PlaybackMode.ORDER,
            playbackModeIconRes(playbackMode),
        )
        np.npToolModeLabel.text = playbackModeLabel
        np.npToolMode.contentDescription = activity.getString(R.string.player_control_mode, playbackModeLabel)
        styleTool(np.npToolSpeed, np.npToolSpeedIcon, np.npToolSpeedLabel, abs(speed - 1f) > 0.001f, R.drawable.ic_speed)
        styleTool(np.npToolAudio, np.npToolAudioIcon, np.npToolAudioLabel, audioOverride, R.drawable.ic_audio_wave)
        styleTool(np.npToolSubtitle, np.npToolSubtitleIcon, np.npToolSubtitleLabel, textOverride, R.drawable.ic_subtitles)
        styleTool(np.npToolPip, np.npToolPipIcon, np.npToolPipLabel, false, R.drawable.ic_pip)
        styleTool(np.npToolFullscreen, np.npToolFullscreenIcon, np.npToolFullscreenLabel, false, R.drawable.ic_fullscreen)
        syncSpeedLabel()
        updatePipButtonState()

        val mediaAccent = ContextCompat.getColor(activity, R.color.media_accent)
        val mediaMuted = ContextCompat.getColor(activity, R.color.media_text_muted)
        val mediaTextColor = ContextCompat.getColor(activity, R.color.media_text)
        chrome.fsMode.setImageResource(playbackModeIconRes(playbackMode))
        chrome.fsMode.imageTintList = ColorStateList.valueOf(
            if (playbackMode != PlaybackMode.ORDER) mediaAccent else mediaMuted
        )
        chrome.fsMode.contentDescription = activity.getString(R.string.player_control_mode, playbackModeLabel)
        chrome.fsSpeed.setTextColor(if (abs(speed - 1f) > 0.001f) mediaAccent else mediaTextColor)
        chrome.fsAudio.imageTintList = ColorStateList.valueOf(if (audioOverride) mediaAccent else mediaMuted)
        chrome.fsSubtitle.imageTintList = ColorStateList.valueOf(if (textOverride) mediaAccent else mediaMuted)
        chrome.fsAudio.alpha = if (kind == MediaKind.VIDEO) 1f else 0.35f
    }

    @Suppress("CyclomaticComplexMethod")
    fun updatePlaybackProgressOnly(ctrl: MediaController) {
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
            // 松手后进度条会继续显示期望位置直到播放器追上，时间文字沿用同一口径
            np.npElapsed.text = formatTime(np.npSeek.displayPositionMs)
            np.npElapsed.setTextColor(ContextCompat.getColor(activity, R.color.media_time))
            np.npTotal.text = if (duration > 0L) formatTime(duration) else ""
        }
        if (!chrome.fsSeek.isDragging) {
            chrome.fsPosition.text = formatTime(chrome.fsSeek.displayPositionMs)
            // 与 npElapsed 对齐：松手后恢复基色，media_accent 只在拖动中显示目标时间
            chrome.fsPosition.setTextColor(ContextCompat.getColor(activity, R.color.media_text))
            chrome.fsDuration.text = if (duration > 0L) formatTime(duration) else "--:--"
        }
        mini.miniProgress.progress = if (duration > 0L) ((position * 1000L) / duration).toInt().coerceIn(0, 1000) else 0
        setMiniBuffering(ctrl.playbackState == Player.STATE_BUFFERING && ctrl.playWhenReady)
        if (item != null) {
            val label = playbackStateLabel(ctrl)
            mini.miniMeta.text = if (duration > 0L) {
                activity.getString(R.string.mini_meta, label, formatTime(position), formatTime(duration))
            } else {
                label
            }
        }
    }

    private fun seekFromUser(targetMs: Long) {
        val ctrl = controllerProvider() ?: return
        val clamped = targetMs.coerceAtLeast(0L)
        ctrl.seekTo(clamped)
        updatePlaybackProgressOnly(ctrl)
        events.refreshAdapterProgress(ctrl.currentMediaItem?.uriString)
    }

    /** 迷你栏缓冲反馈：进度线做 1.2s 呼吸，缓冲结束立即恢复。 */
    private fun setMiniBuffering(buffering: Boolean) {
        val progress = binding.miniPlayer.miniProgress
        if (buffering) {
            if (miniBreathAnimator?.isRunning == true) return
            miniBreathAnimator = ObjectAnimator.ofFloat(progress, View.ALPHA, 1f, 0.35f, 1f).apply {
                duration = MINI_BREATH_MS
                repeatCount = ObjectAnimator.INFINITE
                start()
            }
        } else {
            miniBreathAnimator?.cancel()
            miniBreathAnimator = null
            progress.alpha = 1f
        }
    }

    private fun onScrubStateChanged(scrubbing: Boolean) {
        surface.setScrubbing(scrubbing)
        if (!scrubbing) {
            npPreview.hide()
            fsPreview.hide()
            controllerProvider()?.let { updatePlaybackProgressOnly(it) }
        }
    }

    private fun onScrubTargetChanged(targetMs: Long, fullscreen: Boolean) {
        val ctrl = controllerProvider()
        val item = currentMediaItem(ctrl)
        val duration = currentDurationMs(ctrl, item)
        if (fullscreen) {
            binding.playerChrome.fsPosition.text = formatTime(targetMs)
            binding.playerChrome.fsPosition.setTextColor(ContextCompat.getColor(activity, R.color.media_accent))
            fsPreview.show(targetMs, duration, item)
        } else {
            binding.nowPlayingPage.npElapsed.text = formatTime(targetMs)
            binding.nowPlayingPage.npElapsed.setTextColor(
                ContextCompat.getColor(activity, R.color.media_playback)
            )
            npPreview.show(targetMs, duration, item)
        }
    }

    /** 拖动预览使用与进度同步的总时长：播放器未报时回退条目自带时长。 */
    private fun currentDurationMs(ctrl: MediaController?, item: MediaItemData?): Long {
        val raw = ctrl?.duration ?: C.TIME_UNSET
        return when {
            raw != C.TIME_UNSET && raw > 0L -> raw
            item != null && item.duration > 0L -> item.duration
            else -> 0L
        }
    }

    private fun togglePlayPause() {
        val ctrl = controllerProvider() ?: return
        if (ctrl.playbackState == Player.STATE_ENDED) {
            ctrl.seekToDefaultPosition(ctrl.currentMediaItemIndex)
            ctrl.play()
        } else if (ctrl.playWhenReady) {
            ctrl.pause()
        } else {
            ctrl.play()
        }
        sync()
    }

    private fun skipNext() {
        val ctrl = controllerProvider() ?: return
        if (nextMediaItemFor(ctrl) != null) ctrl.seekToNext()
    }

    private fun skipPrevious() = controllerProvider()?.seekToPrevious()

    /** 打开统一的播放模式抽屉：顺序 / 列表循环 / 单曲循环 / 随机，四态互斥。 */
    private fun openPlaybackModeSheet() {
        val ctrl = controllerProvider() ?: return
        val current = playbackModeOf(ctrl.shuffleModeEnabled, ctrl.repeatMode)
        activity.showPlaybackModeSheet(
            current = current,
            immersive = uiState().immersive,
        ) { mode -> applyPlaybackMode(mode) }
    }

    /** 单一入口应用播放模式：同时设置 shuffle 与 repeat，杜绝两个状态互相叠加。 */
    private fun applyPlaybackMode(mode: PlaybackMode) {
        val ctrl = controllerProvider() ?: return
        val config = playbackModeConfig(mode)
        ctrl.shuffleModeEnabled = config.shuffleEnabled
        ctrl.repeatMode = config.repeatMode
        sync()
    }

    fun updateKeepScreenOn() {
        binding.playerView.keepScreenOn = controllerProvider().isPlayingVideo()
    }

    fun updatePipButtonState() {
        applyPipButtonState(controllerProvider().hasPlayableVideo())
    }

    /** 同步播放页工具 Chip 与全屏 PIP 按钮的可用态 / 透明度。 */
    private fun applyPipButtonState(enabled: Boolean) {
        val npPip = binding.nowPlayingPage.npToolPip
        npPip.isEnabled = enabled
        npPip.alpha = if (enabled) 1f else 0.45f
        val fsPip = binding.playerChrome.fsPip
        fsPip.isEnabled = enabled
        fsPip.alpha = if (enabled) 1f else 0.35f
    }

    private companion object {
        /** 环境光背景模糊半径（px）：大半径让缩略图只保留色块与明暗。 */
        const val AMBIENT_BLUR_RADIUS = 46f

        /** 迷你栏缓冲时进度线呼吸周期。 */
        const val MINI_BREATH_MS = 1_200L
    }
}

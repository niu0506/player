// 播放界面同步：迷你栏、播放页舞台、全屏 chrome 的状态渲染与播放控制动作。
package io.github.niu0506.player.ui.nowplaying

import android.content.res.ColorStateList
import android.view.View
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import io.github.niu0506.player.R
import io.github.niu0506.player.data.formatTime
import io.github.niu0506.player.data.indexOfMediaUri
import io.github.niu0506.player.databinding.ActivityMainBinding
import io.github.niu0506.player.domain.MediaKind
import io.github.niu0506.player.domain.PlaybackMode
import io.github.niu0506.player.domain.displayFolderName
import io.github.niu0506.player.domain.formatSpeedLabel
import io.github.niu0506.player.domain.mediaKindOf
import io.github.niu0506.player.domain.nextSpeedOnTap
import io.github.niu0506.player.domain.playbackModeConfig
import io.github.niu0506.player.domain.playbackModeOf
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.playback.uriString
import io.github.niu0506.player.ui.AppTab
import io.github.niu0506.player.ui.applyPlayerStaticBackgrounds
import io.github.niu0506.player.ui.common.ShapeBackgrounds
import io.github.niu0506.player.ui.common.hasPlayableVideo
import io.github.niu0506.player.ui.common.isPlayingVideo
import io.github.niu0506.player.ui.common.playbackModeIconRes
import io.github.niu0506.player.ui.common.playbackModeLabelRes
import io.github.niu0506.player.ui.common.showPlaybackModeSheet
import java.util.Locale
import kotlin.math.abs

/** 播放界面控制器：迷你栏、播放页与全屏 chrome 的状态渲染及播放控制动作。 */
@OptIn(UnstableApi::class)
@Suppress("TooManyFunctions", "LongParameterList")
internal class PlaybackUiController(
    private val activity: AppCompatActivity,
    private val binding: ActivityMainBinding,
    private val controllerProvider: () -> MediaController?,
    private val playlistProvider: () -> List<MediaItemData>,
    private val currentTabProvider: () -> AppTab,
    private val searchActiveProvider: () -> Boolean,
    private val selectionModeProvider: () -> Boolean,
    private val surface: PlayerSurfaceController,
    private val immersive: () -> Boolean,
    private val trackSelection: () -> TrackSelectionController,
    private val onApplyAppChrome: () -> Unit,
    private val onUpdateHintMetrics: () -> Unit,
    private val onRefreshAdapterProgress: (String?) -> Unit,
    private val onOpenNowPlaying: () -> Unit,
    private val onCollapseNowPlaying: () -> Unit,
    private val onSelectMediaTab: () -> Unit,
    private val onShowQueue: () -> Unit,
) {
    fun setupControllerExtras() {
        binding.applyPlayerStaticBackgrounds()
        setupMiniAndNowPlaying()
        setupFullscreenChrome()
    }

    private fun setupMiniAndNowPlaying() {
        val mini = binding.miniPlayer
        // 整条迷你栏可点开播放页；文字区同样可点，让标题成为最自然的命中目标。
        mini.root.setOnClickListener { onOpenNowPlaying() }
        mini.miniTextArea.setOnClickListener { onOpenNowPlaying() }
        mini.miniPlayPause.setOnClickListener { togglePlayPause() }
        mini.miniNext.setOnClickListener { skipNext() }

        val np = binding.nowPlayingPage
        np.npCollapse.setOnClickListener { onCollapseNowPlaying() }
        np.npQueueBtn.setOnClickListener { onShowQueue() }
        np.npNextup.setOnClickListener { onShowQueue() }
        np.npEmptyAction.setOnClickListener { onSelectMediaTab() }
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
        if (currentTabProvider() != AppTab.PLAY || surface.isImmersive) return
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
        binding.nowPlayingPage.npToolSpeed.text = label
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
        if (currentTabProvider() == AppTab.PLAY && item != null) {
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

    fun handleSurfaceTap() {
        when {
            surface.mode == PlayerSurfaceController.SurfaceMode.MINI -> onOpenNowPlaying()
            surface.isFullscreen && !surface.isInPipMode -> surface.toggleChrome()
            else -> Unit
        }
    }

    /**
     * 工具 Chip：开关语义。方角 8dp + 描边（ShapeBackgrounds.toolChip），
     * 与媒体库胶囊筛选 Chip 形成「开关 / 容器」两种形状语义。
     * 选中底 tonal + on_primary_container（9.05:1 / 9.70:1）。
     */
    private fun styleTool(view: TextView, selected: Boolean, @DrawableRes iconRes: Int?) {
        val color = ContextCompat.getColor(
            activity,
            if (selected) R.color.on_primary_container else R.color.text_secondary,
        )
        view.background = ShapeBackgrounds.toolChip(activity, selected)
        view.setTextColor(color)
        if (iconRes != null) {
            view.setCompoundDrawablesRelativeWithIntrinsicBounds(iconRes, 0, 0, 0)
            view.compoundDrawablePadding =
                activity.resources.getDimensionPixelSize(R.dimen.space_6)
            TextViewCompat.setCompoundDrawableTintList(view, ColorStateList.valueOf(color))
        }
        view.isSelected = selected
    }

    fun sync() {
        val ctrl = controllerProvider()
        val item = currentMediaItem(ctrl)
        val mini = binding.miniPlayer
        val np = binding.nowPlayingPage
        if (ctrl == null || item == null) {
            if (mini.root.isVisible) onApplyAppChrome()
            if (currentTabProvider() == AppTab.PLAY) {
                np.npEmptyState.visibility = View.VISIBLE
                np.npScroll.visibility = View.GONE
            }
            if (!surface.isImmersive) surface.hideSurface()
            onUpdateHintMetrics()
            return
        }
        val kind = mediaKindOf(item)
        bindNowPlayingStage(ctrl, item, kind)
        bindPlaybackButtons(ctrl, item, kind)
        bindToolsAndChrome(ctrl, kind)
        val desiredMini = !searchActiveProvider() && !selectionModeProvider() &&
            currentTabProvider() != AppTab.PLAY && !surface.isImmersive && ctrl.currentMediaItem != null
        if (mini.root.isVisible != desiredMini) onApplyAppChrome()
        updatePlaybackProgressOnly(ctrl)
        surface.onPlaybackStateChanged()
        surface.refreshInfoBarContent()
        surface.ensureValidBounds()
        onUpdateHintMetrics()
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
        if (currentTabProvider() != AppTab.PLAY) return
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
        np.npQueueBtn.contentDescription = activity.getString(R.string.queue_open_desc, playlistProvider().size)
        val nextItem = nextMediaItemFor(ctrl)
        np.npNextup.visibility = if (nextItem != null) View.VISIBLE else View.GONE
        np.npNextTitle.text = nextItem?.name.orEmpty()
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
        // 归一化历史遗留的「随机 + 循环」叠加状态，保证界面显示与实际播放行为一致。
        val playbackConfig = playbackModeConfig(playbackMode)
        if (ctrl.shuffleModeEnabled != playbackConfig.shuffleEnabled) {
            ctrl.shuffleModeEnabled = playbackConfig.shuffleEnabled
        }
        if (ctrl.repeatMode != playbackConfig.repeatMode) {
            ctrl.repeatMode = playbackConfig.repeatMode
        }
        val playbackModeLabel = activity.getString(playbackModeLabelRes(playbackMode))
        val params = ctrl.trackSelectionParameters
        val audioOverride = params.overrides.values.any { it.type == C.TRACK_TYPE_AUDIO }
        val textOverride = params.overrides.values.any { it.type == C.TRACK_TYPE_TEXT } &&
            !params.disabledTrackTypes.contains(C.TRACK_TYPE_TEXT)
        styleTool(np.npToolMode, playbackMode != PlaybackMode.ORDER, playbackModeIconRes(playbackMode))
        np.npToolMode.text = playbackModeLabel
        np.npToolMode.contentDescription = activity.getString(R.string.player_control_mode, playbackModeLabel)
        styleTool(np.npToolSpeed, abs(speed - 1f) > 0.001f, R.drawable.ic_speed)
        styleTool(np.npToolAudio, audioOverride, R.drawable.ic_audio_wave)
        styleTool(np.npToolSubtitle, textOverride, R.drawable.ic_subtitles)
        styleTool(np.npToolPip, false, R.drawable.ic_pip)
        styleTool(np.npToolFullscreen, false, R.drawable.ic_fullscreen)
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
        val pipEnabled = ctrl.hasPlayableVideo()
        chrome.fsPip.isEnabled = pipEnabled
        chrome.fsPip.alpha = if (pipEnabled) 1f else 0.35f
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
            np.npElapsed.text = formatTime(position)
            np.npElapsed.setTextColor(ContextCompat.getColor(activity, R.color.text_primary))
            np.npTotal.text = if (duration > 0L) {
                activity.getString(R.string.now_position_total, formatTime(duration))
            } else {
                ""
            }
        }
        if (!chrome.fsSeek.isDragging) {
            chrome.fsPosition.text = formatTime(position)
            // 与 npElapsed 对齐：松手后恢复基色，media_accent 只在拖动中显示目标时间
            chrome.fsPosition.setTextColor(ContextCompat.getColor(activity, R.color.media_text))
            chrome.fsDuration.text = if (duration > 0L) formatTime(duration) else "--:--"
        }
        mini.miniProgress.progress = if (duration > 0L) ((position * 1000L) / duration).toInt().coerceIn(0, 1000) else 0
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
        onRefreshAdapterProgress(ctrl.currentMediaItem?.uriString)
    }

    private fun onScrubStateChanged(scrubbing: Boolean) {
        surface.setScrubbing(scrubbing)
        if (!scrubbing) controllerProvider()?.let { updatePlaybackProgressOnly(it) }
    }

    private fun onScrubTargetChanged(targetMs: Long, fullscreen: Boolean) {
        if (fullscreen) {
            binding.playerChrome.fsPosition.text = formatTime(targetMs)
            binding.playerChrome.fsPosition.setTextColor(ContextCompat.getColor(activity, R.color.media_accent))
        } else {
            binding.nowPlayingPage.npElapsed.text = formatTime(targetMs)
            binding.nowPlayingPage.npElapsed.setTextColor(ContextCompat.getColor(activity, R.color.primary))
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
            immersive = immersive(),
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
        val enabled = controllerProvider().hasPlayableVideo()
        val pip = binding.nowPlayingPage.npToolPip
        pip.isEnabled = enabled
        pip.alpha = if (enabled) 1f else 0.45f
    }
}

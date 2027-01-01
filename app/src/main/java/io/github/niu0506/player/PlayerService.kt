package io.github.niu0506.player

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

// 后台播放服务：托管 ExoPlayer 与 MediaSession。
internal val MediaItem?.uriString: String?
    get() = this?.localConfiguration?.uri?.toString()

/** 后台播放服务：托管 ExoPlayer 与 MediaSession，负责断点续播、进度落盘与失败跳过。 */
class PlayerService : MediaSessionService(), PlaybackHost {

    private var mediaSession: MediaSession? = null

    private lateinit var playback: PlaybackCoordinator

    private lateinit var focusController: PlaybackFocusController

    private lateinit var repository: MediaRepository

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var queueBinder: QueueBinder

    /** 本次暂停由息屏触发：只接管视频，亮屏时恢复；用户手动恢复播放后清除。 */
    private var pausedByScreenOff = false

    private val player: Player?
        get() = mediaSession?.player

    private val mainHandler = Handler(Looper.getMainLooper())

    private var destroyed = false

    /** 本轮失败 run 的尝试集合与跳过决策；成功播放或被显式重置时清空。 */
    private val errorTracker = PlaybackErrorTracker()

    /** 列表时长索引缓存：源列表实例被仓库替换时才重建。 */
    private var durationIndexSource: List<MediaItemData>? = null
    private var durationIndex: Map<String, Long> = emptyMap()

    private val progress = ProgressCache()

    /** 上一媒体项 uri，用于恢复断点与选中上次播放的条目。 */
    private var lastPlayedUri: String? = null

    private val playerEventListener = object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val previousUri = lastPlayedUri
            // 上一项的完成标记由 onPositionDiscontinuity 按旧条目的位置与时长补记：
            // 换项回调里播放器已经是新条目，取不到旧条目的时长。
            lastPlayedUri = mediaItem.uriString
            lastPlayedUri?.let { repository.setLastItem(it) }
            // 在服务侧续播：界面退后台会释放控制器
            if (shouldRestoreResumeOnTransition(reason, previousUri, mediaItem.uriString)) {
                restoreResumePosition(mediaItem, reason)
            }
            persistProgress()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (!isPlaying) {
                // 暂停立即落盘，ticker 不再续排
                persistProgress()
            } else {
                resetErrorRun()
                playback.consumeFatalFailure()
                scheduleProgressTicker()
            }
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            focusController.onPlayWhenReadyChanged(playWhenReady)
            // 用户/通知栏主动恢复播放后，不再需要亮屏自动续播
            if (playWhenReady) pausedByScreenOff = false
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            focusController.onPlaybackStateChanged(playbackState)
            if (playbackState == Player.STATE_READY) {
                backfillPlaylistDuration()
            }
            if (playbackState != Player.STATE_ENDED) return
            val player = this@PlayerService.player ?: return
            // 顺序播放到末尾后主动暂停
            if (player.repeatMode == Player.REPEAT_MODE_OFF) player.pause()
            // 播完本身就是完成标记，必须在这里显式落盘：onIsPlayingChanged(false) 只在
            // isPlaying 真的发生变化时回调（被音频焦点抑制、从缓冲直接到 ENDED 时不会），
            // 而 pause() 之后 playWhenReady 变 false，5 秒轮询也不再续期。
            persistProgress()
        }

        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int
        ) {
            val sameItem = oldPosition.mediaItemIndex == newPosition.mediaItemIndex
            if (isExplicitSeekToZero(
                    reason,
                    sameItem,
                    oldPosition.positionMs,
                    newPosition.positionMs
                )
            ) {
                this@PlayerService.player
                    ?.currentMediaItem
                    ?.uriString
                    ?.let(progress::clear)
            }
            // 跨条目跳变（seek / 自动连播）：先按旧条目的位置与时长补记。
            // 自动连播时这正是上一项的精确末尾（旧位置已切到新条目），据此写入完成标记。
            if (!sameItem && shouldCacheOldItemOnDiscontinuity(reason)) {
                cacheOldPosition(oldPosition)
            }
            // 同条目非 seek 的位置变化不产生进度
            if (reason != Player.DISCONTINUITY_REASON_SEEK && sameItem) return
            persistProgress()
        }

        override fun onPlayerError(error: PlaybackException) {
            Log.w(TAG, "播放出错: code=${error.errorCode}", error)
            val player = this@PlayerService.player ?: return
            val errorUri = player.currentMediaItem.uriString
            if (error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND &&
                errorUri != null
            ) {
                // 后台也记录缺失，供扫描宽限期判定
                repository.recordMissing(errorUri)
            }

            errorTracker.recordFailure(errorUri)
            val decision = errorTracker.planNext(
                itemUris = playerItemUris(player),
                hasNext = player.hasNextMediaItem(),
                nextIndex = player.nextMediaItemIndex,
                repeatOne = player.repeatMode == Player.REPEAT_MODE_ONE,
            )
            val exhausted = decision.exhausted
            val hasNext = decision.hasNext

            if (hasNext) {
                // 位置交给默认续播策略（C.TIME_UNSET），与 seekToNextMediaItem 一致
                player.seekTo(decision.nextIndex, C.TIME_UNSET)
                player.prepare()
                player.play()
            } else {
                player.pause()
            }

            val event = PlaybackErrorEvent(errorUri, exhausted, hasNext, error.errorCode)
            playback.onPlaybackError(event)
        }
    }

    override fun resetErrorRun() {
        errorTracker.reset()
    }

    /**
     * 息屏 / 亮屏接收器：视频息屏暂停、亮屏恢复；音频不接管，继续后台播放。
     *
     * 在服务层监听而不是界面层：息屏后 Activity 会 stop 并释放控制器，只有服务一直活着。
     */
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_OFF -> onScreenOff()
                Intent.ACTION_SCREEN_ON -> onScreenOn()
            }
        }
    }

    private fun onScreenOff() {
        val player = player ?: return
        val pause = shouldPauseVideoOnScreenOff(isCurrentItemVideo(player), player.playWhenReady)
        pausedByScreenOff = pause
        if (pause) player.pause()
    }

    private fun onScreenOn() {
        val player = player ?: return
        val resume = shouldResumeVideoOnScreenOn(isCurrentItemVideo(player), pausedByScreenOff)
        pausedByScreenOff = false
        if (resume) player.play()
    }

    /** 当前队列条目是否属于视频：优先用媒体库里的条目名，找不到时退回队列条目的 URI / 标题。 */
    private fun isCurrentItemVideo(player: Player): Boolean {
        val mediaItem = player.currentMediaItem ?: return false
        val uri = mediaItem.uriString ?: return false
        val playlistItem = repository.getPlaylist()
            .firstOrNull { mediaKey(it.uri).value == mediaKey(uri).value }
        val name = playlistItem?.name ?: mediaItem.mediaMetadata.title?.toString().orEmpty()
        return mediaKindOf(playlistItem ?: MediaItemData(uri.toUri(), name)) == MediaKind.VIDEO
    }

    override fun dropProgressForSession(keys: Set<String>) {
        progress.drop(keys, player?.currentMediaItem?.uriString)
    }

    override fun clearPendingDropsForSession() {
        progress.clearAllPendingDrops()
    }

    override fun persistProgressNow() {
        persistProgress()
    }

    override fun prepareForLibraryReset() {
        pausedByScreenOff = false
        focusController.release()
        player?.stop()
        player?.clearMediaItems()
        resetErrorRun()
    }

    private fun playerItemUris(player: Player): List<String?> =
        (0 until player.mediaItemCount).map { player.getMediaItemAt(it).uriString }

    private var tickerScheduled = false

    private val progressTicker = Runnable {
        tickerScheduled = false
        if (playback.isResetting) return@Runnable
        // 只要用户还想播、或还有没落盘的进度就继续轮询。缓冲、音频焦点暂失、小窗/息屏
        // 切换都会让 isPlaying 短暂为 false，用它当条件会让轮询就此停摆，后台播放的进度
        // 再也落不了盘；保留待落盘项也让暂停/播完后的失败写库能继续重试。
        if (player?.playWhenReady == true || progress.hasPendingChanges()) {
            persistProgress()
            scheduleProgressTicker()
        }
    }

    private fun scheduleProgressTicker() {
        if (destroyed || playback.isResetting || mediaSession == null) return
        if (tickerScheduled) return
        tickerScheduled = true
        mainHandler.postDelayed(progressTicker, PROGRESS_TICKER_INTERVAL_MS)
    }

    private fun cancelProgressTicker() {
        if (!tickerScheduled) return
        tickerScheduled = false
        mainHandler.removeCallbacks(progressTicker)
    }

    override fun clearProgressForReset() {
        cancelProgressTicker()
        progress.clearAll()
        lastPlayedUri = null
    }

    @OptIn(UnstableApi::class)
    override fun onCreate() {
        super.onCreate()
        val container = (application as PlayerApp).container
        playback = container.playbackCoordinator
        repository = container.playerRepository
        playback.attach(this)

        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                // 焦点由 PlaybackFocusController 自管：失焦后保留播放意图并自动续播
                false
            )
            // 本地播放期间保持 CPU 唤醒（无需 Wi-Fi 锁）
            .setWakeMode(C.WAKE_MODE_LOCAL)
            // 拔出耳机时自动暂停
            .setHandleAudioBecomingNoisy(true)
            .setSeekBackIncrementMs(15_000)
            .setSeekForwardIncrementMs(15_000)
            .build()
        focusController = PlaybackFocusController(this, player)
        player.addListener(playerEventListener)
        mediaSession = buildMediaSession(player)
        queueBinder = QueueBinder(
            environment = ServiceQueueEnvironment(),
            state = ServiceQueueState(),
            playback = playback,
            commands = { this.player?.let(::PlayerQueueCommands) },
            onStateSynced = {},
        )
        // 队列由服务侧按仓库列表持续对齐：界面退后台释放控制器也不会失同步。
        serviceScope.launch {
            repository.playlistFlow.collect { _ ->
                if (!repository.isLoaded) return@collect
                val activePlayer = this@PlayerService.player ?: return@collect
                queueBinder.rebuildQueueAndClearPending(PlayerQueueCommands(activePlayer))
            }
        }
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    @OptIn(UnstableApi::class)
    private fun buildMediaSession(player: Player): MediaSession =
        MediaSession.Builder(this, player)
            // 点击通知 / 锁屏控件时回到界面
            .setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    0,
                    (packageManager.getLaunchIntentForPackage(packageName) ?: Intent(Intent.ACTION_MAIN)
                        .addCategory(Intent.CATEGORY_LAUNCHER)
                        .setPackage(packageName)).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_CLEAR_TOP
                    },
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
            )
            .setCallback(object : MediaSession.Callback {
                override fun onConnectAsync(
                    session: MediaSession,
                    controller: MediaSession.ControllerInfo
                ): ListenableFuture<MediaSession.ConnectionResult> {
                    if (controller.isTrusted) {
                        return super.onConnectAsync(session, controller)
                    }
                    Log.w(TAG, "拒绝不可信媒体控制器: ${controller.packageName}")
                    return Futures.immediateFuture(MediaSession.ConnectionResult.reject())
                }
            })
            .build()

    override fun onGetSession(info: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        persistProgress()
        // 无播放意图时结束服务
        val player = this.player
        if (player == null || !player.playWhenReady) {
            stopSelf()
        }
    }

    private fun cacheCurrentPosition(player: Player) {
        cachePosition(
            player.currentMediaItem.uriString,
            player.currentPosition,
            player.duration
        )
    }

    /**
     * 缓存一条进度。
     *
     * [durationMs] 是播放器解析出的时长；完成标记则按列表（扫描）时长口径写入，
     * 见 [completionMarkerDurationMs]。
     */
    private fun cachePosition(uri: String?, positionMs: Long, durationMs: Long) {
        val markerDurationMs = completionMarkerDurationMs(uri, positionMs, durationMs)
        progress.cache(uri, positionMs, durationMs, markerDurationMs)
    }

    /**
     * 完成标记写入的时长。
     *
     * 播放器解析时长与列表（MediaStore / 扫描）时长可能相差数秒，而读侧一律用列表时长
     * 判断「已播完」（列表进度、续播判定）。只要任一来源判定播完，标记就按列表时长写入：
     * 否则后台播完的条目会因为两个时长口径不一致被当成未播完，还留出一个续播点。
     */
    private fun completionMarkerDurationMs(
        uri: String?,
        positionMs: Long,
        playerDurationMs: Long,
    ): Long {
        val playlistMs = playlistDurationMs(uri)
        return PlaybackProgressPolicy.completionMarkerDuration(
            positionMs = positionMs,
            playerDurationMs = playerDurationMs,
            playlistDurationMs = playlistMs,
        )
    }

    /**
     * 列表（扫描）时长；没有记录时返回 0。
     *
     * 仓库整表替换列表实例，用身份判断即可命中缓存，避免 ticker 每 5 秒在主线程全表扫描。
     */
    private fun playlistDurationMs(uri: String?): Long {
        if (uri == null) return 0L
        val items = repository.getPlaylist()
        if (durationIndexSource !== items) {
            durationIndexSource = items
            durationIndex = playlistDurationIndex(items)
        }
        return playlistDurationFor(durationIndex, uri)
    }

    private fun restoreResumePosition(mediaItem: MediaItem?, reason: Int) {
        val player = this.player ?: return
        if (!shouldRestoreResume(reason, player.currentPosition, RESUME_START_TOLERANCE_MS)) return
        val uri = mediaItem.uriString ?: return
        // 新条目尚未 READY，优先用扫描到的时长判断已看完
        val duration = playlistDurationMs(uri).takeIf { it > 0 }
            ?: player.duration.takeIf { it > 0 }
            ?: 0L
        val position = PlaybackProgressPolicy.resumablePosition(
            repository.getProgress(uri),
            duration,
        ) ?: return
        player.seekTo(player.currentMediaItemIndex, position)
    }

    private fun cacheOldPosition(oldPosition: Player.PositionInfo) {
        val player = this.player ?: return
        // 旧下标属于跳变前的时间线：队列编辑后拿它查当前时间线会指向别的条目。
        // 以旧位置自带的媒体项为准，再按 URI 在当前时间线里找它的声明时长。
        val uri = oldPositionUri(oldPosition) ?: return
        val durationMs = timelineDurationMs(player.currentTimeline, uri)
            .takeIf { it > 0L }
            ?: playlistDurationMs(uri)
        cachePosition(uri, oldPosition.positionMs, durationMs)
    }

    /** [Player.PositionInfo.mediaItem] 是 UnstableApi：集中包一层，供匿名监听器调用。 */
    @OptIn(UnstableApi::class)
    private fun oldPositionUri(oldPosition: Player.PositionInfo): String? =
        oldPosition.mediaItem?.uriString

    /** 在当前时间线里按 URI 找条目的声明时长；条目已被移出队列时返回 0。 */
    private fun timelineDurationMs(timeline: Timeline, uri: String): Long {
        val window = Timeline.Window()
        for (index in 0 until timeline.windowCount) {
            timeline.getWindow(index, window)
            if (window.mediaItem.uriString == uri) return window.durationMs
        }
        return 0L
    }

    private fun persistProgress() {
        // 重置期间不写库
        if (playback.isResetting) return
        val player = this.player ?: return
        // URI 离开队列后解除抑制，避免集合无限增长
        if (progress.hasPendingDrops()) {
            val present = playerItemUris(player).filterNotNull().toSet()
            progress.retainPending(present)
        }
        cacheCurrentPosition(player)
        val removals = progress.pendingRemovals()
        val writes = progress.writes()
        if (writes.isEmpty() && removals.isEmpty()) return
        writeToDisk(writes, removals)
    }

    private fun writeToDisk(writes: Map<String, Long>, removals: Map<String, Long>) {
        val snapshot = progress.snapshot()
        repository.applyProgressUpdates(writes, removals.keys) { persisted ->
            mainHandler.post {
                // 重置已开始，不再更新
                if (playback.isResetting) return@post
                if (persisted) {
                    progress.markPersisted(snapshot, removals)
                } else {
                    progress.markFailed()
                    if (!destroyed) scheduleProgressTicker()
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        persistProgress()
    }

    override fun onDestroy() {
        destroyed = true
        serviceScope.cancel()
        unregisterReceiver(screenReceiver)
        cancelProgressTicker()
        persistProgress()
        focusController.release()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        playback.detach(this)

        super.onDestroy()
    }

    /** 播放器解析出的时长回填到仓库；后台播放同样生效，界面通过列表流刷新。 */
    private fun backfillPlaylistDuration() {
        val player = this.player ?: return
        val uri = player.currentMediaItem?.uriString ?: return
        val duration = player.duration
        if (duration == C.TIME_UNSET || duration <= 0L) return
        val item = repository.getPlaylist().firstOrNull { mediaKey(it.uri) == mediaKey(uri) } ?: return
        if (item.duration == duration) return
        serviceScope.launch { repository.updatePlaylistDuration(item.uri, duration) }
    }

    private inner class ServiceQueueEnvironment : QueueEnvironment {
        override fun playlist(): List<MediaItemData> = repository.getPlaylist()

        override fun isPlaylistLoaded(): Boolean = repository.isLoaded

        override fun progressOf(uri: String): Long? = repository.getProgress(uri)

        override fun lastPlayedUri(): String? = repository.getLastItem()
    }

    private class ServiceQueueState : QueueState {
        override var pendingPlayUri: String? = null
    }

    companion object {
        private const val TAG = "PlayerService"

        private const val PROGRESS_TICKER_INTERVAL_MS = 5000L

        private const val RESUME_START_TOLERANCE_MS = 1_000L
    }
}

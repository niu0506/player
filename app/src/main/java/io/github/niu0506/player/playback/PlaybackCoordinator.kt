// 播放副作用的进程内端口：Activity / 重置流程通过它访问服务，服务本身只依赖 [PlaybackHost]。
package io.github.niu0506.player.playback

import android.content.Context
import androidx.media3.common.Player
import io.github.niu0506.player.data.ExternalMediaStore
import io.github.niu0506.player.data.PlayerRepository
import io.github.niu0506.player.domain.PlaybackProgressPolicy
import io.github.niu0506.player.domain.ProgressWriteDecision
import io.github.niu0506.player.model.mediaKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** 一次播放失败的上报；[exhausted] 表示整份列表都已试过且都失败。 */
internal data class PlaybackErrorEvent(
    val uri: String?,
    val exhausted: Boolean,
    val hasNext: Boolean,
    val errorCode: Int,
)

/** 播放服务向进程内协调器暴露的窄接口；协调器不直接依赖 [PlayerService] 具体类型。 */
internal interface PlaybackHost {
    /** 清空本轮播放失败统计。 */
    fun resetErrorRun()

    /** 抑制当前项被进度 ticker 重新缓存。 */
    fun dropProgressForSession(keys: Set<String>)

    /** 释放所有“不得重新缓存”的抑制。 */
    fun clearPendingDropsForSession()

    /** 立刻把当前播放位置落盘。 */
    fun persistProgressNow()

    /** 清空待落盘进度与上一播放项。 */
    fun clearProgressForReset()

    /** 重置本地数据前停止播放并清空播放器队列。 */
    fun prepareForLibraryReset()
}

/**
 * 播放域的应用级协调器：持有服务端口、重置闸门与事件流。
 *
 * 服务只依赖 [PlaybackHost] 反向接口；界面只依赖本协调器，不再通过全局 object 摸具体服务实例，
 * 也避免 `PlayerService ↔ MainActivity` 的具体类型循环依赖。
 */
internal class PlaybackCoordinator(
    private val deleteProgress: (Set<String>) -> Unit = {},
) {

    @Volatile
    private var host: PlaybackHost? = null

    /** 重置进行中：服务侧禁止写进度。 */
    @Volatile
    var isResetting: Boolean = false
        private set

    private val errorEventsInternal = MutableSharedFlow<PlaybackErrorEvent>(
        extraBufferCapacity = 16
    )

    /** 播放错误事件；界面不可见时会丢弃，致命失败另见 [fatalFailures]。 */
    val errorEvents: SharedFlow<PlaybackErrorEvent> = errorEventsInternal

    /**
     * 最近一次「整份列表都无法播放」的失败。
     *
     * [errorEvents] 没有重放能力，界面不可见时事件直接丢弃；后台播完失败是主场景，
     * 因此把致命失败另存一份，界面进入 STARTED 后取到并消费。
     */
    private val fatalFailureState = MutableStateFlow<PlaybackErrorEvent?>(null)
    val fatalFailures: StateFlow<PlaybackErrorEvent?> = fatalFailureState.asStateFlow()

    // ---- 服务生命周期 ----

    fun attach(target: PlaybackHost) {
        host = target
    }

    fun detach(target: PlaybackHost) {
        // 只在仍是自己时注销，避免旧的 onDestroy 把新实例清掉
        if (host === target) host = null
    }

    // ---- 服务侧上报 ----

    fun onPlaybackError(event: PlaybackErrorEvent) {
        // 记下致命失败：界面不可见时 errorEvents 会丢，回到前台要能补上弹窗
        if (event.exhausted) fatalFailureState.value = event
        errorEventsInternal.tryEmit(event)
    }

    /** 消费掉致命失败，避免回到前台反复弹窗。 */
    fun consumeFatalFailure() {
        fatalFailureState.value = null
    }

    // ---- 界面侧命令 ----

    /**
     * 删除若干条目的播放进度。
     *
     * 写库不依赖服务实例（服务不在也要真的把进度删掉）；只有「抑制当前项被 ticker
     * 重新缓存」这一步需要服务在场 —— 服务不在就没有队列，也就没有立即回写的风险。
     */
    fun dropProgress(uris: Collection<String>) {
        if (uris.isEmpty()) return
        val keys = uris.toSet()
        deleteProgress(keys)
        host?.dropProgressForSession(keys)
    }

    fun dropProgress(uri: String) = dropProgress(listOf(uri))

    /** 释放所有「不得重新缓存」的抑制；服务不在时无事可做。 */
    fun clearAllPendingDrops() {
        host?.clearPendingDropsForSession()
    }

    /** 立刻把当前播放位置落盘；服务不在时无事可做。 */
    fun flushCurrentPosition() {
        host?.persistProgressNow()
    }

    /** 重新开始统计播放错误。 */
    fun resetErrorCount() {
        host?.resetErrorRun()
        consumeFatalFailure()
    }

    /** 进入重置：禁止服务侧写进度，并停播清队。 */
    internal fun beginReset() {
        isResetting = true
        consumeFatalFailure()
        host?.clearProgressForReset()
        host?.prepareForLibraryReset()
    }

    /** 退出重置：无论成功与否都要恢复落盘。 */
    internal fun endReset() {
        host?.clearProgressForReset()
        isResetting = false
    }
}

/**
 * 本地数据重置的单一事务边界。
 *
 * 调用方只发起一次 [reset]；这里统一完成“停播并禁止旧写入 → 删除并重建数据库 → 恢复落盘”，
 * 关键区不随 Activity 销毁而取消，避免 UI 生命周期把重置切成半截状态。
 */
internal class LibraryResetCoordinator(
    private val playback: PlaybackCoordinator,
    private val repository: PlayerRepository,
) {
    private val resetMutex = Mutex()

    suspend fun reset(context: Context): Boolean = resetMutex.withLock {
        val appContext = context.applicationContext
        withContext(Dispatchers.Main.immediate + NonCancellable) {
            playback.beginReset()
            try {
                val reset = repository.resetAllData()
                if (reset) {
                    // 数据库重置成功后再删副本；删除失败不影响数据重置结果。
                    withContext(Dispatchers.IO) {
                        ExternalMediaStore.deleteAllCopies(appContext)
                        ExternalMediaStore.releaseAllPersistedReadPermissions(appContext)
                    }
                }
                reset
            } finally {
                playback.endReset()
            }
        }
    }
}

/** 待落盘进度的内存状态（纯逻辑，便于测试）。 */
internal class ProgressCache {

    private val cached = mutableMapOf<String, Long>()

    /**
     * uri → 删除操作的版本号。
     *
     * 版本用来区分「某次提交时的那一笔删除」与提交之后重新产生的同名删除：落盘回调只能
     * 清掉前者，否则新产生的那笔删除会被吃掉，磁盘上留着进度、重启后复活。
     */
    private val removalVersions = mutableMapOf<String, Long>()

    private var removalSeq = 0L

    /** 已删除但仍在队列中的 uri，不得重新缓存。 */
    private val pendingDrops = mutableSetOf<String>()

    private var lastPersisted: Map<String, Long> = emptyMap()

    /**
     * 缓存一条进度。
     *
     * [durationMs] 是播放器解析出的时长，[markerDurationMs] 是已播完时写入的完成标记
     * 时长（按列表时长口径，见 [PlaybackProgressPolicy]），默认与 [durationMs] 相同。
     */
    fun cache(
        uri: String?,
        positionMs: Long,
        durationMs: Long,
        markerDurationMs: Long = durationMs,
    ) {
        val key = uri?.let { mediaKey(it).value } ?: return
        if (key in pendingDrops) return
        when (val decision = PlaybackProgressPolicy.writeDecision(positionMs, durationMs, markerDurationMs)) {
            is ProgressWriteDecision.Store -> cached[key] = decision.positionMs
            ProgressWriteDecision.Skip -> Unit
        }
    }

    fun clear(uri: String?) {
        val key = uri?.let { mediaKey(it).value } ?: return
        cached.remove(key)
        // 先从快照移除，避免落盘回调把进度复活
        lastPersisted = lastPersisted - key
        removalVersions[key] = ++removalSeq
    }

    fun drop(uris: Collection<String>, currentUri: String?) {
        val currentKey = currentUri?.let { mediaKey(it).value }
        for (uri in uris) {
            val key = mediaKey(uri).value
            cached.remove(key)
            lastPersisted = lastPersisted - key
            if (key == currentKey) pendingDrops.add(key)
        }
    }

    fun retainPending(present: Set<String>) {
        val keys = present.mapTo(HashSet()) { mediaKey(it).value }
        pendingDrops.retainAll(keys)
    }

    fun hasPendingDrops(): Boolean = pendingDrops.isNotEmpty()

    /** 是否还有未落盘的进度（待删除项或值有变化的写入）。 */
    fun hasPendingChanges(): Boolean = removalVersions.isNotEmpty() || writes().isNotEmpty()

    /** 待删除项及其版本；落盘时把版本一并带过去，回调才知道能清哪一版。 */
    fun pendingRemovals(): Map<String, Long> = removalVersions.toMap()

    fun writes(): Map<String, Long> =
        cached.filter { entry -> lastPersisted[entry.key] != entry.value }

    fun snapshot(): Map<String, Long> = cached.toMap()

    fun markPersisted(snapshot: Map<String, Long>, writtenRemovals: Map<String, Long>) {
        // 只清掉「提交时就是这一版」的删除：期间的重新删除必须留着，见 removalVersions
        for ((key, value) in writtenRemovals) {
            if (removalVersions[key] == value) removalVersions.remove(key)
        }
        // 不借旧快照复活写入期间被 clear/drop 的 key。
        lastPersisted = snapshot.filterKeys { it in cached }
    }

    /** 落盘失败：保留删除项并清空快照，下轮全量重写。 */
    fun markFailed() {
        lastPersisted = emptyMap()
    }

    fun clearAllPendingDrops() {
        pendingDrops.clear()
    }

    fun clearAll() {
        cached.clear()
        removalVersions.clear()
        pendingDrops.clear()
        lastPersisted = emptyMap()
    }
}

// ---------- 播放策略纯函数（由 PlayerService 使用，原随服务文件定义） ----------

/** 是否显式 seek 回 0（仅此时清除断点）。 */
internal fun isExplicitSeekToZero(
    reason: Int,
    sameItem: Boolean,
    oldPositionMs: Long,
    newPositionMs: Long,
): Boolean = reason == Player.DISCONTINUITY_REASON_SEEK &&
    sameItem &&
    oldPositionMs > 0L &&
    newPositionMs == 0L

/**
 * 跨条目位置跳变时是否要按旧条目补记进度。
 *
 * 用户 seek 与自动连播都会换到新条目：换项那一刻播放器已经是新条目，旧条目的位置与
 * 时长只剩 [Player.PositionInfo] 里可靠（自动连播时旧位置正是上一项的精确末尾），
 * 据此写入上一项的完成标记。
 */
internal fun shouldCacheOldItemOnDiscontinuity(reason: Int): Boolean =
    reason == Player.DISCONTINUITY_REASON_SEEK ||
        reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION

/**
 * 本轮失败 run 是否已经覆盖整个队列。
 *
 * 用「试过的条目数」而不是「连续错误次数」：从列表中间开始播时，错误次数永远达不到
 * 队列长度。[attempts] 只在拿不到 uri、集合无法增长时负责收敛。
 */
internal fun isPlaylistExhausted(
    itemCount: Int,
    attemptedCount: Int,
    attempts: Int,
): Boolean = itemCount > 0 && (attemptedCount >= itemCount || attempts >= itemCount)

/**
 * 出错后下一个要尝试的条目下标；返回 -1 表示不再自动跳过。
 *
 * 顺着队列往前后若前面还有没试过的条目，就回到最前面那一条继续，这样「整份列表都
 * 无法播放」才可能真正达成；单曲循环不做这个回绕，保持原有语义。
 */
internal fun planErrorSkip(
    exhausted: Boolean,
    hasNext: Boolean,
    nextIndex: Int,
    repeatOne: Boolean,
    untriedIndex: Int,
): Int = when {
    exhausted -> -1
    hasNext -> nextIndex
    repeatOne -> -1
    else -> untriedIndex
}

internal fun shouldRestoreResume(
    reason: Int,
    currentPositionMs: Long,
    toleranceMs: Long,
): Boolean = reason != Player.MEDIA_ITEM_TRANSITION_REASON_SEEK ||
    currentPositionMs <= toleranceMs

/**
 * 换项后是否恢复断点。
 *
 * 播放列表变化也会产生换项：当前项被删除/替换时新条目需要恢复断点；
 * 启动建队等场景 [previousUri] 为空或与 [newUri] 相同，保持原位不动。
 */
internal fun shouldRestoreResumeOnTransition(
    reason: Int,
    previousUri: String?,
    newUri: String?,
): Boolean = when (reason) {
    Player.MEDIA_ITEM_TRANSITION_REASON_AUTO,
    Player.MEDIA_ITEM_TRANSITION_REASON_SEEK -> true

    Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED ->
        previousUri != null && newUri != null && previousUri != newUri

    else -> false
}

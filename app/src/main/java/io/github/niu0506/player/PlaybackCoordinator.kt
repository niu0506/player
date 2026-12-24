/** 播放副作用的进程内端口：Activity / 重置流程通过它访问服务，服务本身只依赖 [PlaybackHost]。 */
package io.github.niu0506.player

import android.content.Context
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
internal class PlaybackCoordinator {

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
        PlayerRepository.applyProgressUpdates(emptyMap(), keys)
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
) {
    private val resetMutex = Mutex()

    suspend fun reset(context: Context): Boolean = resetMutex.withLock {
        val appContext = context.applicationContext
        withContext(Dispatchers.Main.immediate + NonCancellable) {
            playback.beginReset()
            try {
                val reset = PlayerRepository.resetAllData(appContext)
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

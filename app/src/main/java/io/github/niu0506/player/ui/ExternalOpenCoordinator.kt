package io.github.niu0506.player.ui

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import android.provider.OpenableColumns
import io.github.niu0506.player.ExternalMediaStore
import io.github.niu0506.player.MediaItemData
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// 外部打开编排：导入、就绪闸门与待处理播放请求的消费。

/** 跨 Activity 重建保留的待打开媒体；由 MainViewModel 通过 SavedStateHandle 实现。 */
internal interface ExternalOpenState {
    var pendingOpenUri: Uri?

    var pendingOpenName: String?
}

/** 外部文件导入的平台能力；测试全部替换为假实现。 */
internal interface ExternalOpenPlatform {
    /** 查询显示名；失败或为空时返回 null。 */
    suspend fun resolveDisplayName(uri: Uri): String?

    /** 来源支持持久化授权或本身可直接播放时返回 true，无需复制副本。 */
    suspend fun canUseOriginal(uri: Uri, flags: Int): Boolean

    /** 复制到应用私有目录；失败返回 null。 */
    suspend fun copyToAppStorage(uri: Uri, displayName: String): Uri?
}

/** 外部打开消费链路需要的宿主动作；由 MainActivity 适配实现。 */
internal interface ExternalOpenHost {
    fun showImportingHint(): HintHandle?

    fun snackCopyFailed()

    fun unknownName(): String

    fun indexOf(uri: String): Int

    suspend fun addPlaylistItem(item: MediaItemData): List<MediaItemData>

    fun playAt(index: Int)

    fun clearPendingPlayUri()

    fun clearConsumedIntent()
}

/**
 * 外部打开（ACTION_VIEW / ACTION_SEND）的导入与播放协调器。
 *
 * 导入任务在 [scope] 中执行，新一次打开会取消尚未完成的旧任务；
 * 播放消费必须等控制器与列表同时就绪，之后清空待处理状态，保证重建恢复后只播一次。
 */
internal class ExternalOpenCoordinator(
    private val scope: CoroutineScope,
    private val state: ExternalOpenState,
    private val platform: ExternalOpenPlatform,
    private val host: ExternalOpenHost,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private var importJob: Job? = null
    private var consumeJob: Job? = null
    private var controllerReady = false
    private var playlistReady = false
    private var abandoned = false

    /** 处理一次外部打开请求；[uri] 已由调用方从 Intent 中解析。 */
    fun onIntent(uri: Uri, flags: Int) {
        abandoned = false
        // 新一次外部打开覆盖尚未完成的旧任务，避免旧任务实现后抢走播放目标。
        importJob?.cancel()
        importJob = scope.launch {
            val importing = host.showImportingHint()
            try {
                val name = withContext(io) { platform.resolveDisplayName(uri) }
                    ?.takeIf { it.isNotBlank() }
                    ?: host.unknownName()
                // 来源支持持久化授权，或本身就是已获读取权限的媒体库文件时，直接保存原 URI。
                // 后者避免把库里已有的视频再复制一份，导致列表出现重复条目。
                val canUseOriginal = withContext(io) { platform.canUseOriginal(uri, flags) }
                if (!currentCoroutineContext().isActive) return@launch
                if (canUseOriginal) {
                    state.pendingOpenUri = uri
                    state.pendingOpenName = name
                    consumePending()
                    return@launch
                }
                val localUri = withContext(io) {
                    platform.copyToAppStorage(uri, name)
                }
                if (!currentCoroutineContext().isActive) return@launch
                if (localUri == null) {
                    host.snackCopyFailed()
                    return@launch
                }
                state.pendingOpenUri = localUri
                state.pendingOpenName = name
                consumePending()
            } finally {
                importing?.dismiss()
            }
        }
    }

    /** 播放控制器已就绪；与列表就绪一起构成消费闸门。 */
    fun onControllerReady() {
        controllerReady = true
        if (abandoned) {
            // 退后台后残留的待打开请求不再补播；重建出的新实例不受影响。
            state.pendingOpenUri = null
            state.pendingOpenName = null
            return
        }
        consumePending()
    }

    /** 播放列表已装载；与控制器就绪一起构成消费闸门。 */
    fun onPlaylistLoaded() {
        playlistReady = true
        consumePending()
    }

    /** 退到后台：暂停消费；本次实例不再补播，保留状态供重建后的新实例恢复。 */
    fun onStopped() {
        controllerReady = false
        abandoned = true
    }

    private fun consumePending() {
        if (!canConsume() || consumeJob?.isActive == true) return
        consumeJob = scope.launch {
            try {
                consumePendingNow()
            } finally {
                consumeJob = null
            }
        }
    }

    private fun canConsume(): Boolean = !abandoned && controllerReady && playlistReady

    private suspend fun consumePendingNow() {
        if (!canConsume()) return
        val uri = state.pendingOpenUri ?: return
        val name = state.pendingOpenName ?: host.unknownName()

        var index = host.indexOf(uri.toString())
        if (index < 0) {
            // 外部打开的文件也要落到排序位置上，否则新加的条目会一直沉在末尾
            host.addPlaylistItem(MediaItemData(uri, name))
            index = host.indexOf(uri.toString())
        }
        // 添加被拒绝时保留待打开状态，等下一次就绪再消费，不能静默丢掉请求。
        if (index < 0) return
        state.pendingOpenUri = null
        state.pendingOpenName = null
        host.playAt(index)
        // 外部打开请求优先于列表点击
        host.clearPendingPlayUri()
        // 已消费外部意图：避免界面重建（如切换字体大小）时重复播放
        host.clearConsumedIntent()
    }
}

// 外部文件导入的 Android 平台实现：显示名查询、持久化授权与私有副本复制。
internal class AndroidExternalOpenPlatform(
    private val context: Context,
) : ExternalOpenPlatform {

    override suspend fun resolveDisplayName(uri: Uri): String? {
        val signal = CancellationSignal()
        val cancellation = currentCoroutineContext()[Job]
            ?.invokeOnCompletion { if (it != null) signal.cancel() }
        return try {
            val queried = runCatching {
                context.contentResolver.query(
                    uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, signal
                )?.use { cursor -> if (cursor.moveToFirst()) cursor.getString(0) else null }
            }.getOrNull()
            queried?.takeIf { it.isNotBlank() }
                ?: uri.lastPathSegment?.substringAfterLast('/')?.takeIf { it.isNotBlank() }
        } finally {
            cancellation?.dispose()
        }
    }

    override suspend fun canUseOriginal(uri: Uri, flags: Int): Boolean =
        ExternalMediaStore.takePersistableReadPermission(context, uri, flags) ||
            ExternalMediaStore.canPlayDirectly(context, uri)

    override suspend fun copyToAppStorage(uri: Uri, displayName: String): Uri? =
        ExternalMediaStore.copyToAppStorage(context, uri, displayName)
}

// 播放队列绑定：差分重建、选中播放、待播补播与断点恢复。
package io.github.niu0506.player.ui.queue

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import io.github.niu0506.player.data.indexOfMediaUri
import io.github.niu0506.player.domain.QueueEdit
import io.github.niu0506.player.domain.QueueItemSnapshot
import io.github.niu0506.player.domain.contiguousAddEnd
import io.github.niu0506.player.domain.fallbackQueueStartIndex
import io.github.niu0506.player.domain.planQueueDiff
import io.github.niu0506.player.domain.resumablePositionMs
import io.github.niu0506.player.domain.shouldKeepLivePositionOnSelect
import io.github.niu0506.player.domain.shouldSeekOnRestore
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.model.mediaKey
import io.github.niu0506.player.playback.PlaybackCoordinator
import io.github.niu0506.player.playback.uriString

/** 跨配置重建保留的待播点击；由 MainViewModel 通过 SavedStateHandle 实现。 */
internal interface QueueState {
    var pendingPlayUri: String?
}

/** 队列绑定器读取的列表与播放记录；由 MainActivity 适配仓库与界面状态。 */
internal interface QueueEnvironment {
    fun playlist(): List<MediaItemData>

    fun isPlaylistLoaded(): Boolean

    fun progressOf(uri: String): Long?

    fun lastPlayedUri(): String?
}

/** 播放控制器队列能力；测试替换为假实现，避免依赖 final 的 MediaController。 */
internal interface QueueCommands {
    val itemCount: Int
    val currentIndex: Int
    val currentUri: String?
    val currentPosition: Long
    val hasCurrentItem: Boolean
    val isEnded: Boolean
    val playWhenReady: Boolean
    val isPlaying: Boolean

    fun uriAt(index: Int): String?

    fun titleAt(index: Int): String?

    /** [startIndex] 小于 0 表示整体替换队列；否则从该下标开始并保持原播放位置。 */
    fun setItems(items: List<MediaItemData>, startIndex: Int = -1, positionMs: Long? = null)

    fun addItems(index: Int, items: List<MediaItemData>)

    fun removeAt(index: Int)

    fun move(fromIndex: Int, toIndex: Int)

    fun replaceAt(index: Int, item: MediaItemData)

    fun seekTo(index: Int, positionMs: Long)

    fun seekToDefaultPosition(index: Int)

    fun play()
}

/**
 * 播放队列与列表快照的绑定器。
 *
 * 队列差分、选中播放与断点恢复都在这里完成；Activity 只提供当前列表、仓库进度和播放器适配。
 */
internal class QueueBinder(
    private val environment: QueueEnvironment,
    private val state: QueueState,
    private val playback: PlaybackCoordinator,
    private val commands: () -> QueueCommands?,
    private val onStateSynced: () -> Unit,
) {
    /** 差分更新队列，并在队列与列表对齐后清掉待释放的进度抑制。 */
    fun rebuildQueueAndClearPending(ctrl: QueueCommands) {
        rebuildQueueIfNeeded(ctrl)
        if (queueMatchesPlaylist(ctrl)) {
            playback.clearAllPendingDrops()
        }
    }

    /** 差分更新队列，避免整体重建导致断音；必要时才整体重建。 */
    fun rebuildQueueIfNeeded(ctrl: QueueCommands) {
        if (queueMatchesPlaylist(ctrl)) return
        val currentPlaylist = environment.playlist()
        if (currentPlaylist.isEmpty()) {
            ctrl.setItems(emptyList())
            return
        }

        val curUri = ctrl.currentUri
        val curPos = ctrl.currentPosition
        val curIdx = curUri?.let { indexOfMediaUri(currentPlaylist, it) } ?: -1
        val queue = (0 until ctrl.itemCount).map { index ->
            QueueItemSnapshot(
                uri = ctrl.uriAt(index).orEmpty(),
                title = ctrl.titleAt(index),
            )
        }
        val target = currentPlaylist.map { QueueItemSnapshot(it.uri.toString(), it.name) }
        val plan = planQueueDiff(queue, target, curUri)

        // 当前项被移除或状态异常时整体重建
        if (plan.requiresFullReset || (ctrl.hasCurrentItem && curUri == null)) {
            resetQueue(ctrl, currentPlaylist, queue, curIdx, curPos)
            return
        }

        applyEdits(ctrl, currentPlaylist, plan.edits)
    }

    /**
     * 列表点击播放。
     *
     * 启动阶段（控制器重连、仓库加载、静默扫描）界面已可交互，但队列可能尚未就绪：
     * 此时先暂存点击，等初始化流程补齐队列后再播，避免点击丢失或按下标误播。
     */
    fun playSelectedMedia(uri: String) {
        val ctrl = commands()
        if (ctrl == null || !environment.isPlaylistLoaded()) {
            state.pendingPlayUri = uri
            return
        }
        val currentPlaylist = environment.playlist()
        val index = indexOfMediaUri(currentPlaylist, uri)
        if (index < 0) {
            state.pendingPlayUri = null
            return
        }
        state.pendingPlayUri = null
        // 队列可能还没与列表对齐（如服务重建后为空），先补齐再按下标 seek
        rebuildQueueIfNeeded(ctrl)
        if (index !in 0 until ctrl.itemCount) return
        playback.resetErrorCount()
        playback.flushCurrentPosition()
        seekToResume(ctrl, currentPlaylist, index)
        ctrl.play()
    }

    /** 初始化流程结束后补播用户在控制器就绪前点选的条目。 */
    fun playPendingSelection() {
        val pending = state.pendingPlayUri ?: return
        state.pendingPlayUri = null
        playSelectedMedia(pending)
    }

    /** 按上次播放记录定位当前项；只在没有待播点击且播放器空闲时生效。 */
    fun restoreLastPlayed() {
        val ctrl = commands() ?: return
        // 用户已点选待播条目时不再抢占当前项
        if (state.pendingPlayUri != null) return
        if (ctrl.playWhenReady || ctrl.isPlaying) return
        val lastUri = environment.lastPlayedUri() ?: return
        val currentPlaylist = environment.playlist()
        val index = indexOfMediaUri(currentPlaylist, lastUri)
        if (index !in currentPlaylist.indices) return

        seekToResume(ctrl, currentPlaylist, index, restoring = true)
        onStateSynced()
    }

    private fun queueMatchesPlaylist(ctrl: QueueCommands): Boolean {
        val currentPlaylist = environment.playlist()
        if (ctrl.itemCount != currentPlaylist.size) return false
        for (i in currentPlaylist.indices) {
            val queueUri = ctrl.uriAt(i) ?: return false
            if (mediaKey(queueUri) != mediaKey(currentPlaylist[i].uri.toString())) return false
            val queueTitle = ctrl.titleAt(i)
            if (queueTitle != null && queueTitle != currentPlaylist[i].name) return false
        }
        return true
    }

    private fun resetQueue(
        ctrl: QueueCommands,
        currentPlaylist: List<MediaItemData>,
        queue: List<QueueItemSnapshot>,
        curIdx: Int,
        curPos: Long,
    ) {
        if (curIdx >= 0) {
            // 仅在当前项仍在列表时先落盘
            playback.flushCurrentPosition()
            ctrl.setItems(currentPlaylist, curIdx, curPos)
            return
        }
        // 当前项已被删除：从旧当前下标对应的后继开始，保持与单条删除一致的顺延语义；
        // 不能走无参 setItems，那会无条件回到第一首。
        ctrl.setItems(
            currentPlaylist,
            fallbackQueueStartIndex(
                oldQueueUris = queue.map { it.uri },
                currentIndex = ctrl.currentIndex,
                targetUris = currentPlaylist.map { it.uri.toString() },
            ),
            null,
        )
    }

    // 下标按执行到该步时的队列状态计算，必须顺序执行；
    // 连续插入合并为一次 addItems，避免多次队列回调。
    private fun applyEdits(
        ctrl: QueueCommands,
        currentPlaylist: List<MediaItemData>,
        edits: List<QueueEdit>,
    ) {
        var cursor = 0
        while (cursor < edits.size) {
            val edit = edits[cursor]
            if (edit is QueueEdit.Add) {
                cursor = addContiguous(ctrl, currentPlaylist, edits, cursor)
            } else {
                applyEdit(ctrl, currentPlaylist, edit)
                cursor++
            }
        }
    }

    private fun addContiguous(
        ctrl: QueueCommands,
        currentPlaylist: List<MediaItemData>,
        edits: List<QueueEdit>,
        start: Int,
    ): Int {
        val startIndex = (edits[start] as QueueEdit.Add).index
        val items = mutableListOf<MediaItemData>()
        val end = contiguousAddEnd(edits, start)
        var cursor = start
        while (cursor < end) {
            val add = edits[cursor] as QueueEdit.Add
            items += currentPlaylist[add.index]
            cursor++
        }
        ctrl.addItems(startIndex, items)
        return cursor
    }

    private fun applyEdit(
        ctrl: QueueCommands,
        currentPlaylist: List<MediaItemData>,
        edit: QueueEdit,
    ) {
        when (edit) {
            is QueueEdit.Remove -> ctrl.removeAt(edit.index)
            is QueueEdit.Move -> ctrl.move(edit.fromIndex, edit.toIndex)
            is QueueEdit.Replace -> ctrl.replaceAt(edit.index, currentPlaylist[edit.index])
            is QueueEdit.Add -> error("队列插入已在上面的合并分支处理")
        }
    }

    /**
     * 按播放记忆定位到 [index]：有断点回到断点，无断点回到条目开头。
     *
     * [restoring] 为 true 表示这是界面「恢复上次播放」。两条路径都以服务侧的实时位置为准，
     * 不把正在播放的进度退回可能过期的落盘断点（见 [shouldSeekOnRestore] 与
     * [shouldKeepLivePositionOnSelect]）。
     */
    private fun seekToResume(
        ctrl: QueueCommands,
        currentPlaylist: List<MediaItemData>,
        index: Int,
        restoring: Boolean = false,
    ) {
        val item = currentPlaylist.getOrNull(index)
        val pos = item?.let {
            resumablePositionMs(environment.progressOf(it.uri.toString()), it.duration)
        }
        val isCurrentItem = ctrl.currentIndex == index
        val livePosition = ctrl.currentPosition
        if (restoring) {
            if (!shouldSeekOnRestore(pos != null, isCurrentItem, livePosition)) return
        } else if (shouldKeepLivePositionOnSelect(isCurrentItem, ctrl.isEnded, livePosition)) {
            return
        }
        if (pos != null) ctrl.seekTo(index, pos)
        else ctrl.seekToDefaultPosition(index)
    }
}

// MediaController 的队列命令适配：把 MediaItemData 构建为 Media3 媒体项并转发队列操作。
internal class MediaControllerQueueCommands(
    private val controller: MediaController,
) : QueueCommands {
    override val itemCount: Int get() = controller.mediaItemCount
    override val currentIndex: Int get() = controller.currentMediaItemIndex
    override val currentUri: String? get() = controller.currentMediaItem.uriString
    override val currentPosition: Long get() = controller.currentPosition
    override val hasCurrentItem: Boolean get() = controller.currentMediaItem != null
    override val isEnded: Boolean get() = controller.playbackState == Player.STATE_ENDED
    override val playWhenReady: Boolean get() = controller.playWhenReady
    override val isPlaying: Boolean get() = controller.isPlaying

    override fun uriAt(index: Int): String? = controller.getMediaItemAt(index).uriString

    override fun titleAt(index: Int): String? =
        controller.getMediaItemAt(index).mediaMetadata.title?.toString()

    override fun setItems(items: List<MediaItemData>, startIndex: Int, positionMs: Long?) {
        val mediaItems = items.map(::buildMediaItem)
        if (startIndex < 0) {
            controller.setMediaItems(mediaItems)
        } else {
            controller.setMediaItems(mediaItems, startIndex, positionMs ?: C.TIME_UNSET)
        }
    }

    override fun addItems(index: Int, items: List<MediaItemData>) {
        controller.addMediaItems(index, items.map(::buildMediaItem))
    }

    override fun removeAt(index: Int) {
        controller.removeMediaItem(index)
    }

    override fun move(fromIndex: Int, toIndex: Int) {
        controller.moveMediaItem(fromIndex, toIndex)
    }

    override fun replaceAt(index: Int, item: MediaItemData) {
        controller.replaceMediaItem(index, buildMediaItem(item))
    }

    override fun seekTo(index: Int, positionMs: Long) {
        controller.seekTo(index, positionMs)
    }

    override fun seekToDefaultPosition(index: Int) {
        controller.seekToDefaultPosition(index)
    }

    override fun play() {
        controller.play()
    }

    private fun buildMediaItem(item: MediaItemData): MediaItem =
        MediaItem.Builder()
            .setUri(item.uri)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(item.name).build())
            .build()
}

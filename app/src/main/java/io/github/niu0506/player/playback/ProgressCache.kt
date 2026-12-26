package io.github.niu0506.player.playback

import io.github.niu0506.player.domain.PlaybackProgressPolicy
import io.github.niu0506.player.domain.ProgressWriteDecision
import io.github.niu0506.player.model.mediaKey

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

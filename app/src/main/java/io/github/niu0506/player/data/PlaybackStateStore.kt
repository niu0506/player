// 播放状态 store：播放进度与上次播放项的权威内存状态及落盘。
package io.github.niu0506.player.data

import io.github.niu0506.player.model.mediaKey

internal class PlaybackStateStore(
    private val core: RepositoryCore,
    private val onAuxiliaryWriteResult: (Boolean) -> Unit,
) {
    private companion object {
        const val PROGRESS_DELETE_CHUNK = 500
    }

    @Volatile
    private var progressState: Map<String, Long> = emptyMap()

    @Volatile
    private var lastItemState: String? = null

    fun getProgress(uri: String): Long? = progressState[mediaKey(uri).value]

    fun getLastItem(): String? = lastItemState

    /** 调用方需持有核心 stateLock。 */
    fun applyLoadedLocked(progress: Map<String, Long>, lastItem: String?) {
        progressState = progress
        lastItemState = lastItem
    }

    /** 清空进度与上次播放项；调用方需持有核心 stateLock。 */
    fun clearAllLocked() {
        progressState = emptyMap()
        lastItemState = null
    }

    /** 批量应用进度变更（0 不覆盖旧值）；[onPersisted] 报告落盘结果。 */
    fun applyProgressUpdates(
        writes: Map<String, Long>,
        removes: Set<String> = emptySet(),
        onPersisted: (Boolean) -> Unit = {}
    ) {
        // 0 不覆盖旧值：内存与数据库共用同一次过滤
        val validWrites = buildMap {
            for ((key, value) in writes) {
                if (value > 0) put(mediaKey(key).value, value)
            }
        }
        val removesSnapshot = removes.mapTo(HashSet()) { mediaKey(it).value }
        if (validWrites.isEmpty() && removesSnapshot.isEmpty()) {
            onPersisted(true)
            return
        }
        core.dispatchWrite(
            memPart = {
                progressState = mergeProgressMap(progressState, validWrites, removesSnapshot)
            },
            dbPart = {
                // 绑定参数有上限，批量删除按块提交
                for (chunk in removesSnapshot.chunked(PROGRESS_DELETE_CHUNK)) {
                    progressDao().deleteAll(chunk.toSet())
                }
                if (validWrites.isNotEmpty()) {
                    progressDao().upsertAll(
                        validWrites.map { ProgressEntity(it.key, it.value) }
                    )
                }
            },
            onComplete = onPersisted
        )
    }

    fun setLastItem(uri: String) {
        val key = mediaKey(uri).value
        core.dispatchWrite(
            memPart = { lastItemState = key },
            dbPart = { kvDao().put(KvEntity(KEY_LAST_ITEM, key)) },
            onComplete = onAuxiliaryWriteResult,
        )
    }
}

/** 合并进度：先删除再写入，同一 URI 以写入为准。 */
internal fun mergeProgressMap(
    disk: Map<String, Long>,
    writes: Map<String, Long>,
    removes: Set<String>
): Map<String, Long> {
    val merged = disk.toMutableMap()
    for (uri in removes) merged.remove(uri)
    for ((key, value) in writes) {
        if (value > 0) merged[key] = value
    }
    return merged
}

/** 把旧库中以原始 URI 存储的进度归并到统一 MediaKey；别名冲突取最大进度。 */
internal fun canonicalizeProgressMap(raw: Map<String, Long>): Map<String, Long> {
    val canonical = LinkedHashMap<String, Long>(raw.size)
    for ([key1, value] in raw) {
        val key = mediaKey(key1).value
        val previous = canonical[key]
        canonical[key] = if (previous == null) value else maxOf(previous, value)
    }
    return canonical
}

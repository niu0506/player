// 缺失记录 store：扫描宽限期所需的缺失计数与 KV 持久化。
package io.github.niu0506.player.data

import io.github.niu0506.player.model.mediaKey
import org.json.JSONObject

internal class MissingRecordsStore(
    private val core: RepositoryCore,
    private val onAuxiliaryWriteResult: (Boolean) -> Unit,
) {
    @Volatile
    private var missingState: Map<String, MissingInfo> = emptyMap()

    fun getMissingInfo(uri: String): MissingInfo? = missingState[mediaKey(uri).value]

    /** 供合并重试读取当前内存快照。 */
    fun snapshot(): Map<String, MissingInfo> = missingState

    /** 调用方需持有核心 stateLock。 */
    fun applyLoadedLocked(missing: Map<String, MissingInfo>) {
        missingState = missing
    }

    /** 清空缺失记录；调用方需持有核心 stateLock。 */
    fun clearAllLocked() {
        missingState = emptyMap()
    }

    fun recordMissing(uri: String) {
        val key = mediaKey(uri).value
        updateMissingState { current ->
            if (current.containsKey(key)) {
                current
            } else {
                current + (key to MissingInfo(System.currentTimeMillis(), 0))
            }
        }
    }

    /** 用本轮扫描结果对账缺失记录（未见到 +1，见到即恢复）。 */
    fun updateMissingRecords(
        missingUris: Collection<String>,
        observedUris: Collection<String>,
        removedUris: Collection<String> = emptySet(),
    ) {
        val now = System.currentTimeMillis()
        val missingKeys = missingUris.map { mediaKey(it).value }
        val observedKeys = observedUris.map { mediaKey(it).value }
        val removedKeys = removedUris.map { mediaKey(it).value }
        updateMissingState { current ->
            mergeMissingRecords(current, missingKeys, observedKeys, removedKeys, now)
        }
    }

    private fun updateMissingState(
        transform: (Map<String, MissingInfo>) -> Map<String, MissingInfo>
    ) {
        if (core.isLoaded) {
            var snapshot: Map<String, MissingInfo>? = null
            synchronized(core.stateLock) {
                // 重置期间不再写入，避免清空后又被加回内存
                if (core.isResetting) return
                val newState = transform(missingState)
                if (newState == missingState) return
                missingState = newState
                snapshot = newState
            }
            val state = snapshot ?: return
            core.dispatchWrite(
                memPart = {},
                dbPart = { kvDao().put(KvEntity(KEY_MISSING_URIS, encodeMissingJson(state))) },
                onComplete = onAuxiliaryWriteResult,
            )
            return
        }
        // 加载尚未完成：延后到加载结束后，在库中加载出的状态上应用。
        // 若同步改内存，加载会用库值覆盖它，随后排队的写任务还会把库里的
        // 缺失记录覆盖成加载前的旧快照。
        var snapshot: Map<String, MissingInfo>? = null
        core.dispatchWrite(
            memPart = {
                val newState = transform(missingState)
                if (newState != missingState) {
                    missingState = newState
                    snapshot = newState
                }
            },
            dbPart = {
                snapshot?.let {
                    kvDao().put(KvEntity(KEY_MISSING_URIS, encodeMissingJson(it)))
                }
            },
            onComplete = onAuxiliaryWriteResult,
        )
    }
}

internal data class MissingInfo(
    val firstMissingMs: Long,
    val missCount: Int,
)

/** 缺失记录同样按 MediaKey 归并：首次缺失取更早时间，未见次数取更大值。 */
internal fun canonicalizeMissingMap(
    raw: Map<String, MissingInfo>
): Map<String, MissingInfo> {
    val canonical = LinkedHashMap<String, MissingInfo>(raw.size)
    for ([key1, info] in raw) {
        val key = mediaKey(key1).value
        val previous = canonical[key]
        canonical[key] = if (previous == null) {
            info
        } else {
            MissingInfo(
                firstMissingMs = minOf(previous.firstMissingMs, info.firstMissingMs),
                missCount = maxOf(previous.missCount, info.missCount),
            )
        }
    }
    return canonical
}

/** 缺失记录状态迁移：删除优先，见到即恢复，未见到计数 +1。 */
internal fun mergeMissingRecords(
    current: Map<String, MissingInfo>,
    missingUris: Collection<String>,
    observedUris: Collection<String>,
    removedUris: Collection<String>,
    now: Long,
): Map<String, MissingInfo> {
    val missingSet = missingUris.toSet()
    val removedSet = removedUris.toSet()
    val newState = HashMap(current)
    for (uri in removedSet) newState.remove(uri)
    for (uri in observedUris) {
        if (uri !in missingSet) newState.remove(uri)
    }
    for (uri in missingUris) {
        if (uri in removedSet) continue
        val prev = current[uri]
        newState[uri] = if (prev == null) {
            MissingInfo(now, 1)
        } else {
            MissingInfo(prev.firstMissingMs, prev.missCount + 1)
        }
    }
    return newState
}

/** 解析缺失记录 JSON；非法数据跳过。 */
internal fun parseMissingJson(json: String?): Map<String, MissingInfo> {
    if (json.isNullOrEmpty()) return emptyMap()
    return try {
        val obj = JSONObject(json)
        buildMap {
            for (key in obj.keys()) {
                val value = obj.optJSONObject(key) ?: continue
                val first = value.optLong("first", 0L)
                val count = value.optInt("count", 0)
                if (first > 0L) put(key, MissingInfo(first, count))
            }
        }
    } catch (_: Exception) {
        emptyMap()
    }
}

internal fun encodeMissingJson(map: Map<String, MissingInfo>): String {
    val obj = JSONObject()
    for ([uri, info] in map) {
        obj.put(
            uri,
            JSONObject()
                .put("first", info.firstMissingMs)
                .put("count", info.missCount)
        )
    }
    return obj.toString()
}

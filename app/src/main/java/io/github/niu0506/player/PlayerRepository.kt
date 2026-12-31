package io.github.niu0506.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.json.JSONException
import org.json.JSONObject
import kotlin.time.Duration.Companion.milliseconds

// 数据层门面：组合播放列表 / 播放状态 / 缺失记录 store，并维护附属 KV 的合并重试。
// 持久化引擎见 RepositoryCore.kt；播放列表与扫描对账见 PlaylistStore.kt。

/** 数据层门面：组合播放列表/播放状态/缺失记录 store，并维护附属 KV 的合并重试。 */
internal class PlayerRepository(context: Context) {
    private val core = RepositoryCore(context)
    private val playlistStore = PlaylistStore(core)
    private val playbackStore = PlaybackStateStore(core) { onAuxiliaryWriteResult(it) }
    private val missingStore = MissingRecordsStore(core) { onAuxiliaryWriteResult(it) }

    /** 上次播放项、缺失记录的合并重试任务。 */
    private var auxiliaryRetryJob: Job? = null
    private var auxiliaryRetryDelayMs = AUX_RETRY_INITIAL_MS

    init {
        core.configure(
            loadStores = ::loadStores,
            clearAllStoresLocked = ::clearAllStoresLocked,
            clearNonPlaylistStoresLocked = ::clearNonPlaylistStoresLocked,
        )
    }

    val writeFailures: Flow<Unit> get() = core.writeFailures

    fun ensureLoaded() = core.ensureLoaded()

    suspend fun awaitLoaded(): Boolean = core.awaitLoaded()

    suspend fun resetAllData(): Boolean = core.resetAllData()

    fun getPlaylist(): List<MediaItemData> = playlistStore.getPlaylist()

    fun applyScanResult(
        scannedVideos: List<MediaItemData>?,
        scannedAudios: List<MediaItemData>?,
        removedUris: Set<String>,
    ): ScanReconcileResult? = playlistStore.applyScanResult(scannedVideos, scannedAudios, removedUris)

    /** 删除播放列表条目；内存立即生效，落盘异步合并。 */
    fun removePlaylistItem(uri: Uri): List<MediaItemData> = playlistStore.removePlaylistItem(uri)

    /** 批量移除条目（外部来源或已获系统确认删除的设备文件）；只改列表，不触碰设备文件。 */
    fun removePlaylistItems(uris: Collection<String>): List<MediaItemData> =
        playlistStore.removePlaylistItems(uris)

    /** 撤销删除：仍不存在时插回原位置。 */
    fun restorePlaylistItem(item: MediaItemData, index: Int): List<MediaItemData> =
        playlistStore.restorePlaylistItem(item, index)

    /** 外部来源入列；已存在时不重复添加。 */
    fun addPlaylistItem(item: MediaItemData): List<MediaItemData> =
        playlistStore.addPlaylistItem(item)

    /** 更新单条时长；内存立即可见，供进度完成判定读取。 */
    fun updatePlaylistDuration(uri: Uri, duration: Long): List<MediaItemData> =
        playlistStore.updatePlaylistDuration(uri, duration)

    fun getProgress(uri: String): Long? = playbackStore.getProgress(uri)

    /** 批量应用进度变更（0 不覆盖旧值）；[onPersisted] 报告落盘结果。 */
    fun applyProgressUpdates(
        writes: Map<String, Long>,
        removes: Set<String> = emptySet(),
        onPersisted: (Boolean) -> Unit = {},
    ) = playbackStore.applyProgressUpdates(writes, removes, onPersisted)

    fun getLastItem(): String? = playbackStore.getLastItem()

    fun setLastItem(uri: String) = playbackStore.setLastItem(uri)

    internal fun getMissingInfo(uri: String): MissingInfo? = missingStore.getMissingInfo(uri)

    fun recordMissing(uri: String) = missingStore.recordMissing(uri)

    /** 用本轮扫描结果对账缺失记录（未见到 +1，见到即恢复）。 */
    fun updateMissingRecords(
        missingUris: Collection<String>,
        observedUris: Collection<String>,
        removedUris: Collection<String> = emptySet(),
    ) = missingStore.updateMissingRecords(missingUris, observedUris, removedUris)

    private fun onAuxiliaryWriteResult(success: Boolean) {
        if (success) return
        synchronized(core.stateLock) { scheduleAuxiliaryRetryLocked() }
    }

    /** 调用方持有核心 stateLock。 */
    private fun scheduleAuxiliaryRetryLocked() {
        if (core.isResetting || auxiliaryRetryJob?.isActive == true) return
        val delayMs = auxiliaryRetryDelayMs
        auxiliaryRetryDelayMs = (delayMs * 2).coerceAtMost(AUX_RETRY_MAX_MS)
        auxiliaryRetryJob = core.persistScope.launch {
            delay(delayMs.milliseconds)
            synchronized(core.stateLock) { auxiliaryRetryJob = null }
            flushAuxiliaryState()
        }
    }

    /** 把内存中的 KV 权威值重新写一遍；用于失败后的合并重试。 */
    private fun flushAuxiliaryState() {
        val generation = core.captureWriteGeneration() ?: return
        core.dispatchWrite(
            memPart = {},
            dbPart = {
                playbackStore.getLastItem()?.let { kvDao().put(KvEntity(KEY_LAST_ITEM, it)) }
                kvDao().put(KvEntity(KEY_MISSING_URIS, encodeMissingJson(missingStore.snapshot())))
            }
        ) { success ->
            synchronized(core.stateLock) {
                if (generation != core.currentWriteGeneration()) return@synchronized
                if (success) {
                    auxiliaryRetryDelayMs = AUX_RETRY_INITIAL_MS
                } else {
                    scheduleAuxiliaryRetryLocked()
                }
            }
        }
    }

    private fun clearAllStoresLocked() {
        playlistStore.clearAllLocked()
        auxiliaryRetryJob?.cancel()
        auxiliaryRetryJob = null
        auxiliaryRetryDelayMs = AUX_RETRY_INITIAL_MS
        playbackStore.clearAllLocked()
        missingStore.clearAllLocked()
    }

    /** 清空进度等附属状态但保留播放列表草稿，供加载失败后重试合并。 */
    private fun clearNonPlaylistStoresLocked() {
        playbackStore.clearAllLocked()
        missingStore.clearAllLocked()
    }

    /** 打开数据库后加载各 store；在核心 stateLock 内一次发布播放列表与附属状态。 */
    private suspend fun loadStores(database: PlayerDatabase) {
        val storedEntities = database.playlistDao().getAll()
        val storedPlaylist = storedEntities.map {
            MediaItemData(it.uri.toUri(), it.name, it.duration, it.folder)
        }.distinctBy { mediaKey(it.uri) }
        val progress = database.progressDao().getAll().associate { it.uri to it.positionMs }
        val lastItem = database.kvDao().get(KEY_LAST_ITEM)
        val missing = parseMissingJson(database.kvDao().get(KEY_MISSING_URIS))

        val loadedPlaylist = core.withStateLock {
            val loaded = playlistStore.applyLoadedLocked(storedPlaylist)
            playbackStore.applyLoadedLocked(progress, lastItem)
            missingStore.applyLoadedLocked(missing)
            loaded
        }
        // 加载期间草稿合并产生的新顺序直接随本次加载补写，避免只停留在内存。
        if (loadedPlaylist != storedPlaylist) {
            val mergedEntities = toPlaylistEntities(loadedPlaylist)
            database.playlistDao().replaceAll(mergedEntities)
            core.withStateLock { playlistStore.setPersistedEntitiesLocked(mergedEntities) }
        } else {
            // 记录数据库当前快照，供后续增量写计算差异。
            core.withStateLock { playlistStore.setPersistedEntitiesLocked(storedEntities) }
        }
    }

    companion object {
        private const val AUX_RETRY_INITIAL_MS = 5_000L
        private const val AUX_RETRY_MAX_MS = 60_000L

        /** 无法即时确认时的删除宽限期，避免瞬时不可用导致误删。 */
        internal const val MISSING_DELETE_GRACE_MS = 24 * 60 * 60 * 1000L
    }
}

// 播放状态 store：播放进度与上次播放项的权威内存状态及落盘。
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
        val positiveWrites = buildMap {
            for ((key, value) in writes) {
                if (value > 0) put(mediaKey(key).value, value)
            }
        }
        val removesSnapshot = removes.mapTo(HashSet()) { mediaKey(it).value }
        if (positiveWrites.isEmpty() && removesSnapshot.isEmpty()) {
            onPersisted(true)
            return
        }
        core.dispatchWrite(
            memPart = {
                progressState = mergeProgressMap(progressState, positiveWrites, removesSnapshot)
            },
            dbPart = {
                // 绑定参数有上限，批量删除按块提交
                for (chunk in removesSnapshot.chunked(PROGRESS_DELETE_CHUNK)) {
                    progressDao().deleteAll(chunk.toSet())
                }
                if (positiveWrites.isNotEmpty()) {
                    progressDao().upsertAll(
                        positiveWrites.map { ProgressEntity(it.key, it.value) }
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

// 缺失记录 store：扫描宽限期所需的缺失计数与 KV 持久化。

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

private const val LOG_TAG = "PlayerRepository"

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
    } catch (e: JSONException) {
        Log.w(LOG_TAG, "缺失记录解析失败，忽略损坏数据", e)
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

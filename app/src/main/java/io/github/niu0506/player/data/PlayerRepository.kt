// 数据层门面：组合播放列表 / 播放状态 / 缺失记录 store，并维护附属 KV 的合并重试。
// 持久化引擎见 RepositoryCore.kt；扫描对账纯函数见 ScanReconcile.kt。
package io.github.niu0506.player.data

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.room.withTransaction
import io.github.niu0506.player.domain.PlaylistOrderMode
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.model.mediaKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

internal class PlayerRepository(context: Context) {
    private val core = RepositoryCore(context)
    private val playlistStore = PlaylistStore(core) { onAuxiliaryWriteResult(it) }
    private val playbackStore = PlaybackStateStore(core) { onAuxiliaryWriteResult(it) }
    private val missingStore = MissingRecordsStore(core) { onAuxiliaryWriteResult(it) }

    /** 排序模式、上次播放项、缺失记录的合并重试任务。 */
    private var auxiliaryRetryJob: Job? = null
    private var auxiliaryRetryDelayMs = AUX_RETRY_INITIAL_MS

    init {
        core.configure(
            loadStores = ::loadStores,
            finishLoadLocked = { playlistStore.clearPendingOrderModeLocked() },
            clearAllStoresLocked = ::clearAllStoresLocked,
            clearNonPlaylistStoresLocked = ::clearNonPlaylistStoresLocked,
        )
    }

    val writeFailures: Flow<Unit> get() = core.writeFailures

    fun ensureLoaded() = core.ensureLoaded()

    suspend fun awaitLoaded(): Boolean = core.awaitLoaded()

    suspend fun resetAllData(): Boolean = core.resetAllData()

    fun getPlaylist(): List<MediaItemData> = playlistStore.getPlaylist()

    /** 当前权威排序模式；UI 展示排序名称与分组时读取。 */
    fun getPlaylistOrderMode(): PlaylistOrderMode = playlistStore.getPlaylistOrderMode()

    fun applyScanResult(
        scannedVideos: List<MediaItemData>?,
        scannedAudios: List<MediaItemData>?,
        removedUris: Set<String>,
    ): ScanReconcileResult = playlistStore.applyScanResult(scannedVideos, scannedAudios, removedUris)

    /** 删除播放列表条目；内存立即生效，落盘异步合并。 */
    fun removePlaylistItem(uri: Uri): List<MediaItemData> = playlistStore.removePlaylistItem(uri)

    /** 批量移除条目（外部来源或已获系统确认删除的设备文件）；只改列表，不触碰设备文件。 */
    fun removePlaylistItems(uris: Collection<String>): List<MediaItemData> =
        playlistStore.removePlaylistItems(uris)

    fun movePlaylistItemByKey(fromKey: String, toKey: String): List<MediaItemData> =
        playlistStore.movePlaylistItemByKey(fromKey, toKey)

    /** 切换排序模式并立即重排权威列表；自定义顺序被覆盖前由界面确认。 */
    fun setPlaylistOrder(mode: PlaylistOrderMode): List<MediaItemData> =
        playlistStore.setPlaylistOrder(mode)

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
                kvDao().put(KvEntity(KEY_ORDER_MODE, playlistStore.getPlaylistOrderMode().name))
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
        }
        val rawProgress = database.progressDao().getAll()
        val progress = canonicalizeProgressMap(
            rawProgress.associate { it.uri to it.positionMs }
        )
        val rawLastItem = database.kvDao().get(KEY_LAST_ITEM)
        val lastItem = rawLastItem?.let { mediaKey(it).value }
        val rawMissingJson = database.kvDao().get(KEY_MISSING_URIS)
        val rawMissing = parseMissingJson(rawMissingJson)
        val missing = canonicalizeMissingMap(rawMissing)
        val orderMode = PlaylistOrderMode.fromKey(database.kvDao().get(KEY_ORDER_MODE))

        // 旧版本以原始 URI 为键的记录在加载时归并到统一 MediaKey，避免删除后复活。
        if (rawProgress.size != progress.size ||
            rawProgress.any { it.uri != mediaKey(it.uri).value }
        ) {
            database.withTransaction {
                database.progressDao().clear()
                if (progress.isNotEmpty()) {
                    database.progressDao().upsertAll(
                        progress.map { ProgressEntity(it.key, it.value) }
                    )
                }
            }
        }
        if (missing != rawMissing) {
            database.kvDao().put(KvEntity(KEY_MISSING_URIS, encodeMissingJson(missing)))
        }
        if (rawLastItem != null && rawLastItem != lastItem) {
            database.kvDao().put(KvEntity(KEY_LAST_ITEM, lastItem))
        }

        val loadedPlaylist = core.withStateLock {
            val loaded = playlistStore.applyLoadedLocked(storedPlaylist, orderMode)
            playbackStore.applyLoadedLocked(progress, lastItem)
            missingStore.applyLoadedLocked(missing)
            loaded
        }
        // 加载期间的排序选择要一并落库，避免内存已切换而数据库仍是旧模式。
        if (loadedPlaylist.orderMode != orderMode) {
            database.kvDao().put(KvEntity(KEY_ORDER_MODE, loadedPlaylist.orderMode.name))
        }
        // 草稿或旧排序规则产生的新顺序直接随本次加载补写，避免只停留在内存。
        if (loadedPlaylist.playlist != storedPlaylist) {
            val mergedEntities = toPlaylistEntities(loadedPlaylist.playlist)
            database.playlistDao().replaceAll(mergedEntities)
            core.withStateLock { playlistStore.setPersistedEntitiesLocked(mergedEntities) }
        } else {
            // 保留数据库里的原始 sortOrder 快照，后续增量写能修正历史遗留顺序。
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

// 播放列表 store：内存列表、排序模式、扫描对账与增量落盘。
package io.github.niu0506.player.data

import android.net.Uri
import io.github.niu0506.player.domain.PlaylistOrderMode
import io.github.niu0506.player.domain.diffPlaylistEntities
import io.github.niu0506.player.domain.mergePlaylistOnLoad
import io.github.niu0506.player.domain.movePlaylistItemByKey
import io.github.niu0506.player.domain.playlistWithDuration
import io.github.niu0506.player.domain.playlistWithExternalItem
import io.github.niu0506.player.domain.playlistWithRestoredItem
import io.github.niu0506.player.domain.playlistWithoutUri
import io.github.niu0506.player.domain.playlistWithoutUris
import io.github.niu0506.player.domain.sortPlaylistForMode
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.model.mediaKey
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.milliseconds

internal data class PlaylistLoadResult(
    val playlist: List<MediaItemData>,
    val orderMode: PlaylistOrderMode,
)

/** 播放列表 store：内存列表、排序模式、扫描对账与增量落盘。 */
internal class PlaylistStore(
    private val core: RepositoryCore,
    private val onAuxiliaryWriteResult: (Boolean) -> Unit,
) {
    private companion object {
        const val PLAYLIST_PERSIST_CHUNK = 500
        const val PLAYLIST_RETRY_INITIAL_MS = 5_000L
        const val PLAYLIST_RETRY_MAX_MS = 60_000L
    }

    @Volatile
    private var playlistState: List<MediaItemData> = emptyList()

    /** 数据库里当前确信存在的播放列表快照，供增量落盘计算差异。 */
    @Volatile
    private var persistedPlaylistEntities: List<PlaylistItemEntity> = emptyList()

    /** 播放列表写任务合并：同一次在途任务期间的多次编辑只追加一次后续写。 */
    private var playlistPersistInFlight = false
    private var playlistPersistDirty = false
    private var playlistPersistToken = 0L
    private var playlistRetryJob: Job? = null
    private var playlistRetryDelayMs = PLAYLIST_RETRY_INITIAL_MS

    @Volatile
    private var orderModeState: PlaylistOrderMode = PlaylistOrderMode.DEFAULT

    /**
     * 加载完成前用户拖拽产生的自定义顺序。
     *
     * 加载期间拖拽会先改内存草稿并把模式记为 MANUAL；加载合并时优先采用它，
     * 避免被数据库里的旧模式覆盖。
     * 成功加载后由 [clearPendingOrderModeLocked] 清空（受核心 stateLock 保护）。
     */
    private var pendingOrderMode: PlaylistOrderMode? = null

    fun getPlaylist(): List<MediaItemData> = playlistState

    /** 当前权威顺序模式；UI 判断是否按文件夹分组时读取。 */
    fun getPlaylistOrderMode(): PlaylistOrderMode = orderModeState

    /** 调用方需持有核心 stateLock。 */
    fun applyLoadedLocked(
        storedPlaylist: List<MediaItemData>,
        orderMode: PlaylistOrderMode,
    ): PlaylistLoadResult {
        val draft = playlistState
        // 加载完成前用户拖拽产生的自定义顺序优先于数据库里的旧模式。
        val mode = pendingOrderMode ?: orderMode
        // 加载失败期间用户扫描/外链打开产生的内存草稿需保留，并按当前顺序模式重排。
        // 自定义顺序必须原样保留数据库里的顺序，不能在启动时被自然序冲掉。
        val merged = if (draft.isEmpty()) {
            sortPlaylistForMode(storedPlaylist, mode)
        } else {
            val combined = mergePlaylistOnLoad(storedPlaylist, draft)
            sortPlaylistForMode(combined, mode)
        }
        orderModeState = mode
        playlistState = merged
        return PlaylistLoadResult(merged, mode)
    }

    /** 调用方需持有核心 stateLock。 */
    fun setPersistedEntitiesLocked(entities: List<PlaylistItemEntity>) {
        persistedPlaylistEntities = entities
    }

    /** 加载窗口内的自定义顺序已合并进内存并排队落盘，清掉待合并标记。 */
    fun clearPendingOrderModeLocked() {
        pendingOrderMode = null
    }

    /** 清空内存状态与落盘/重试任务；调用方需持有核心 stateLock。 */
    fun clearAllLocked() {
        playlistState = emptyList()
        // 重置/重建数据库后旧的落盘任务与重试都必须作废。
        playlistPersistToken++
        playlistPersistInFlight = false
        playlistPersistDirty = false
        playlistRetryJob?.cancel()
        playlistRetryJob = null
        playlistRetryDelayMs = PLAYLIST_RETRY_INITIAL_MS
        persistedPlaylistEntities = emptyList()
        orderModeState = PlaylistOrderMode.DEFAULT
        pendingOrderMode = null
    }

    private data class PlaylistUpdate(
        val playlist: List<MediaItemData>,
        val changed: Boolean,
    )

    /**
     * 播放列表唯一写入口：在内存中原子完成变换并立即发布，随后把最新快照排进串行落盘队列。
     * 加载尚未完成时编辑留在内存，成功加载后再与库内列表合并并补写。
     */
    private fun mutatePlaylistState(
        transform: (List<MediaItemData>) -> List<MediaItemData>
    ): PlaylistUpdate {
        val generation = core.captureWriteGeneration()
            ?: return PlaylistUpdate(playlistState, changed = false)
        val update = synchronized(core.stateLock) {
            if (core.currentWriteGeneration() != generation) {
                return PlaylistUpdate(playlistState, changed = false)
            }
            val previous = playlistState
            // 兜底去重，避免主键冲突写出脏数据
            val candidate = transform(previous).distinctBy { mediaKey(it.uri) }
            if (candidate == previous) {
                PlaylistUpdate(previous, changed = false)
            } else {
                playlistState = candidate
                PlaylistUpdate(candidate, changed = true)
            }
        }
        if (update.changed) enqueuePlaylistPersist()
        return update
    }

    /** 落盘任务总是读取执行时的最新内存列表，天然合并连续编辑。 */
    private fun enqueuePlaylistPersist() {
        val token = synchronized(core.stateLock) {
            playlistPersistDirty = true
            if (playlistPersistInFlight) return
            playlistRetryJob?.cancel()
            playlistRetryJob = null
            playlistPersistInFlight = true
            playlistPersistDirty = false
            playlistPersistToken++
            playlistPersistToken
        }
        dispatchPlaylistPersist(token)
    }

    private fun dispatchPlaylistPersist(token: Long) {
        var written: List<PlaylistItemEntity>? = null
        core.dispatchWrite(
            memPart = {},
            dbPart = {
                val entities = toPlaylistEntities(playlistState)
                written = entities
                applyPlaylistPersistDiff(entities)
            }
        ) { success ->
            val nextToken = synchronized(core.stateLock) {
                // 重置或新一轮写任务已接管：旧回调不得覆盖新的快照/重试状态。
                if (playlistPersistToken != token) return@synchronized null
                if (success) {
                    written?.let { persistedPlaylistEntities = it }
                    playlistRetryDelayMs = PLAYLIST_RETRY_INITIAL_MS
                    playlistRetryJob?.cancel()
                    playlistRetryJob = null
                }
                playlistPersistInFlight = false
                if (playlistPersistDirty) {
                    playlistPersistDirty = false
                    playlistPersistInFlight = true
                    playlistPersistToken++
                    playlistPersistToken
                } else {
                    if (!success) schedulePlaylistPersistRetryLocked()
                    null
                }
            }
            nextToken?.let(::dispatchPlaylistPersist)
        }
    }

    /** 使用当前持久化快照做差量写库；扫描/单个时长变化不再整表重写。 */
    private suspend fun PlayerDatabase.applyPlaylistPersistDiff(
        desired: List<PlaylistItemEntity>,
    ) {
        val diff = diffPlaylistEntities(persistedPlaylistEntities, desired)
        for (chunk in diff.deletes.chunked(PLAYLIST_PERSIST_CHUNK)) {
            playlistDao().deleteAll(chunk.toSet())
        }
        for (chunk in diff.upserts.chunked(PLAYLIST_PERSIST_CHUNK)) {
            playlistDao().insertAll(chunk)
        }
    }

    /** 失败后按退避重试；调用方持有核心 stateLock。 */
    private fun schedulePlaylistPersistRetryLocked() {
        if (core.isResetting || playlistRetryJob?.isActive == true) return
        val delayMs = playlistRetryDelayMs
        playlistRetryDelayMs = (delayMs * 2).coerceAtMost(PLAYLIST_RETRY_MAX_MS)
        playlistRetryJob = core.persistScope.launch {
            delay(delayMs.milliseconds)
            val token = synchronized(core.stateLock) {
                playlistRetryJob = null
                when {
                    core.isResetting -> null
                    playlistPersistInFlight -> {
                        playlistPersistDirty = true
                        null
                    }
                    else -> {
                        playlistPersistInFlight = true
                        playlistPersistDirty = false
                        playlistPersistToken++
                        playlistPersistToken
                    }
                }
            }
            if (token != null) dispatchPlaylistPersist(token)
        }
    }

    /** 扫描对账：基于当前权威列表原子合并，并返回本次增删结果。 */
    fun applyScanResult(
        scannedVideos: List<MediaItemData>?,
        scannedAudios: List<MediaItemData>?,
        removedUris: Set<String>,
    ): ScanReconcileResult {
        var result: ScanReconcileResult? = null
        val update = mutatePlaylistState { current ->
            reconcilePlaylist(
                current = current,
                scannedVideos = scannedVideos,
                scannedAudios = scannedAudios,
                removedUris = removedUris,
                orderMode = orderModeState,
            ).also { result = it }.playlist
        }
        return result ?: ScanReconcileResult(
            playlist = update.playlist,
            addedCount = 0,
            removedCount = 0,
        )
    }

    /** 删除播放列表条目；内存立即生效，落盘异步合并。 */
    fun removePlaylistItem(uri: Uri): List<MediaItemData> =
        mutatePlaylistState { playlistWithoutUri(it, uri) }.playlist

    /** 批量移除条目（外部来源或已获系统确认删除的设备文件）；只改列表，不触碰设备文件。 */
    fun removePlaylistItems(uris: Collection<String>): List<MediaItemData> =
        mutatePlaylistState { playlistWithoutUris(it, uris) }.playlist

    /**
     * 队列拖拽落位：按 URI key 定位被移动项和目标项。
     *
     * 队列抽屉打开期间扫描可能改变列表，按下标提交会移动错条目；key 不受列表增删影响。
     */
    fun movePlaylistItemByKey(fromKey: String, toKey: String): List<MediaItemData> {
        var switchedToManual = false
        val update = mutatePlaylistState { current ->
            val moved = movePlaylistItemByKey(current, fromKey, toKey)
            if (moved !== current && orderModeState != PlaylistOrderMode.MANUAL) {
                orderModeState = PlaylistOrderMode.MANUAL
                if (!core.isLoaded) pendingOrderMode = PlaylistOrderMode.MANUAL
                switchedToManual = true
            }
            moved
        }
        if (switchedToManual) persistOrderMode()
        return update.playlist
    }

    private fun persistOrderMode() {
        core.dispatchWrite(
            memPart = {},
            dbPart = { kvDao().put(KvEntity(KEY_ORDER_MODE, orderModeState.name)) },
            onComplete = onAuxiliaryWriteResult,
        )
    }

    /** 撤销删除：仍不存在时插回原位置。 */
    fun restorePlaylistItem(item: MediaItemData, index: Int): List<MediaItemData> =
        mutatePlaylistState { playlistWithRestoredItem(it, item, index) }.playlist

    /** 外部来源入列；已存在时不重复添加。 */
    fun addPlaylistItem(item: MediaItemData): List<MediaItemData> =
        mutatePlaylistState { playlistWithExternalItem(it, item, orderModeState) }.playlist

    /** 更新单条时长；内存立即可见，供进度完成判定读取。 */
    fun updatePlaylistDuration(uri: Uri, duration: Long): List<MediaItemData> =
        mutatePlaylistState { playlistWithDuration(it, uri, duration) }.playlist
}

internal fun toPlaylistEntities(items: List<MediaItemData>): List<PlaylistItemEntity> =
    items.mapIndexed { index, item ->
        PlaylistItemEntity(item.uri.toString(), item.name, item.duration, index, item.folderKey)
    }

// 扫描对账纯函数：元数据合并、列表增删排序与缺失项清理判定。

internal const val MIN_SCAN_DURATION_MS = 5_000L

/** 用扫描结果刷新名称、时长与文件夹；未扫描到的条目保持原样。 */
internal fun mergeScannedMetadata(
    items: List<MediaItemData>,
    scanned: List<MediaItemData>
): List<MediaItemData> {
    if (items.isEmpty() || scanned.isEmpty()) return items
    val scannedByKey = scanned.associateBy { mediaKey(it.uri) }
    var changed = false
    val merged = items.map { item ->
        val scannedItem = scannedByKey[mediaKey(item.uri)] ?: return@map item
        val name = scannedItem.name.ifBlank { item.name }
        val duration = if (scannedItem.duration > 0) scannedItem.duration else item.duration
        if (name == item.name &&
            duration == item.duration &&
            scannedItem.folderKey == item.folderKey
        ) {
            item
        } else {
            changed = true
            item.copy(name = name, duration = duration, folderKey = scannedItem.folderKey)
        }
    }
    return if (changed) merged else items
}

internal data class ScanReconcileResult(
    val playlist: List<MediaItemData>,
    val addedCount: Int,
    val removedCount: Int,
)

/** 删除消失项、追加新文件、刷新元数据并重排；手动与静默扫描都导入新文件。 */
internal fun reconcilePlaylist(
    current: List<MediaItemData>,
    scannedVideos: List<MediaItemData>?,
    scannedAudios: List<MediaItemData>?,
    removedUris: Set<String>,
    orderMode: PlaylistOrderMode = PlaylistOrderMode.DEFAULT,
): ScanReconcileResult {
    val afterPrune = if (removedUris.isEmpty()) {
        current
    } else {
        current.filterNot { it.uri.toString() in removedUris }
    }
    val scanned = scannedVideos.orEmpty() + scannedAudios.orEmpty()
    val newItems = buildList {
        val seen = afterPrune.map { mediaKey(it.uri).value }.toMutableSet()
        for (item in scanned) {
            if (item.duration >= MIN_SCAN_DURATION_MS && seen.add(mediaKey(item.uri).value)) {
                add(item)
            }
        }
    }
    val appended = afterPrune + newItems
    val merged = mergeScannedMetadata(appended, scanned)
    // 自定义顺序下已有条目的相对顺序绝不被扫描改变，新发现条目追加在末尾；
    // 默认模式按文件夹自然序重排（与原行为完全一致）。
    val ordered = sortPlaylistForMode(merged, orderMode)
    return ScanReconcileResult(
        playlist = ordered,
        addedCount = newItems.size,
        removedCount = current.size - afterPrune.size,
    )
}

internal data class PruneCandidates(
    val missingUris: Set<String>,
    val observedUris: Set<String>,
    val removedUris: Set<String>,
)

/**
 * 判断可删除的缺失条目：单条复核确认或宽限期到期。
 * [allowGraceDelete] 为 false 时（例如可移除卷未挂载）即使宽限期到点也保留条目。
 */
internal fun decidePruneCandidates(
    playlistSnapshot: List<MediaItemData>,
    videoKeys: Set<String>?,
    audioKeys: Set<String>?,
    videoPrefix: String,
    audioPrefix: String,
    canConfirmImmediately: Boolean,
    missingInfo: (String) -> MissingInfo?,
    confirmedDeleted: (Uri) -> Boolean,
    now: Long,
    graceMs: Long,
    allowGraceDelete: Boolean = true,
): PruneCandidates {
    val missingNow = mutableSetOf<String>()
    val observedNow = mutableSetOf<String>()
    val removedUris = mutableSetOf<String>()
    val videoKeyPrefix = mediaKey(videoPrefix).value + "/"
    val audioKeyPrefix = mediaKey(audioPrefix).value + "/"
    for ((uri) in playlistSnapshot) {
        val uriStr = uri.toString()
        val key = mediaKey(uri).value
        val keys = when {
            key.startsWith(videoKeyPrefix) -> videoKeys
            key.startsWith(audioKeyPrefix) -> audioKeys
            else -> null
        } ?: continue
        observedNow.add(uriStr)
        if (key in keys) continue
        missingNow.add(uriStr)
        val prev = missingInfo(uriStr)
        val graceExpired = allowGraceDelete && prev != null && prev.missCount >= 1 &&
            now - prev.firstMissingMs >= graceMs
        val confirmed = canConfirmImmediately && confirmedDeleted(uri)
        if (graceExpired || confirmed) removedUris.add(uriStr)
    }
    return PruneCandidates(missingNow, observedNow, removedUris)
}

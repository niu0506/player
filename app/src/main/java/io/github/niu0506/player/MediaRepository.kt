@file:Suppress("TooManyFunctions", "TooGenericExceptionCaught")
package io.github.niu0506.player

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * 媒体库仓库：Room 是唯一事实源。
 *
 * 写命令经唯一互斥锁串行提交事务，提交后从数据库刷新内存只读快照；
 * 界面与播放服务只订阅 [playlistFlow] 并读取快照，不再各自维护/同步副本。
 */
internal class MediaRepository(context: Context) {
    private data class ProgressRecord(
        val positionMs: Long,
        val durationMs: Long,
        val completed: Boolean,
        val updatedAt: Long,
    )

    private val appContext = context.applicationContext
    private val database = PlayerDatabase.open(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writeMutex = Mutex()

    private val _playlist = kotlinx.coroutines.flow.MutableStateFlow<List<MediaItemData>>(emptyList())
    val playlistFlow: StateFlow<List<MediaItemData>> = _playlist.asStateFlow()

    private val writeFailureChannel = Channel<Unit>(Channel.CONFLATED)
    val writeFailures: Flow<Unit> = writeFailureChannel.receiveAsFlow()

    @Volatile
    private var progressCache: Map<String, ProgressRecord> = emptyMap()

    @Volatile
    private var missingCache: Map<String, MissingInfo> = emptyMap()

    @Volatile
    private var lastPlayedCache: String? = null

    @Volatile
    private var managedFileNames: Set<String> = emptySet()

    @Volatile
    private var loaded = false

    @Volatile
    private var resetEpoch = 0L
    private var loadJob: Job? = null

    init {
        ensureLoaded()
    }

    val isLoaded: Boolean get() = loaded

    fun ensureLoaded() {
        if (loaded) return
        synchronized(this) {
            if (loaded || loadJob?.isActive == true) return
            loadJob = scope.launch { loadOnce() }
        }
    }

    suspend fun awaitLoaded(): Boolean {
        ensureLoaded()
        synchronized(this) { loadJob }?.join()
        return loaded
    }

    fun getPlaylist(): List<MediaItemData> = _playlist.value

    fun getProgress(uri: String): Long? = progressCache[mediaKey(uri).value]?.positionMs

    fun getLastItem(): String? = lastPlayedCache

    fun getMissingInfo(uri: String): MissingInfo? = missingCache[mediaKey(uri).value]

    // ---------- 加载与重置 ----------

    private suspend fun loadOnce() {
        try {
            writeMutex.withLock {
                database.withTransaction {
                    database.progressDao().deleteOlderThan(System.currentTimeMillis() - PROGRESS_TTL_MS)
                }
                reloadAllLocked()
            }
            loaded = true
            runCatching {
                ExternalMediaStore.cleanupOrphanedCopies(appContext, managedFileNames)
            }.onFailure { Log.w(TAG, "清理未登记的外部副本失败", it) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "数据库加载失败", e)
        }
    }

    private suspend fun reloadAllLocked() {
        _playlist.value = sortPlaylist(database.playlistDao().getAll().map(::toMediaItem))
        progressCache = database.progressDao().getAll().associate {
            it.mediaKey to ProgressRecord(it.positionMs, it.durationMs, it.completed, it.updatedAt)
        }
        missingCache = database.missingRecordDao().getAll().associate {
            it.mediaKey to MissingInfo(it.firstMissingAt, it.missCount)
        }
        lastPlayedCache = database.appStateDao().getLastPlayedKey()
        managedFileNames = database.managedFileDao().getAll().mapTo(HashSet()) { it.fileName }
    }

    suspend fun resetAllData(): Boolean = withContext(Dispatchers.IO) {
        resetEpoch++
        try {
            writeMutex.withLock {
                database.withTransaction {
                    database.playlistDao().clear()
                    database.progressDao().clear()
                    database.managedFileDao().clear()
                    database.missingRecordDao().clear()
                    database.appStateDao().clear()
                }
                _playlist.value = emptyList()
                progressCache = emptyMap()
                missingCache = emptyMap()
                lastPlayedCache = null
                managedFileNames = emptySet()
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportFailure("重置本地数据失败", e)
            false
        }
    }

    // ---------- 播放列表命令 ----------

    suspend fun applyScanResult(
        scannedVideos: List<MediaItemData>?,
        scannedAudios: List<MediaItemData>?,
        removedUris: Set<String>,
    ): ScanReconcileResult? {
        val epoch = resetEpoch
        return try {
            withWriteLock(epoch, null) {
                val current = _playlist.value
                val result = reconcilePlaylist(current, scannedVideos, scannedAudios, removedUris)
                if (result.playlist != current) {
                    database.withTransaction {
                        database.playlistDao().clear()
                        database.playlistDao().upsertAll(result.playlist.map(::toPlaylistEntity))
                    }
                    _playlist.value = sortPlaylist(result.playlist)
                }
                result
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportFailure("扫描结果落库失败", e)
            null
        }
    }

    suspend fun removePlaylistItem(uri: Uri): List<MediaItemData> = removePlaylistKeys(listOf(uri))

    suspend fun removePlaylistItems(uris: Collection<String>): List<MediaItemData> =
        removePlaylistKeys(uris.map { it.toUri() })

    private suspend fun removePlaylistKeys(uris: Collection<Uri>): List<MediaItemData> {
        val keys = uris.map { mediaKey(it).value }.distinct()
        if (keys.isEmpty()) return _playlist.value
        return try {
            withWriteLock(resetEpoch, _playlist.value) {
                val current = _playlist.value
                val updated = playlistWithoutUris(current, uris.map { it.toString() })
                if (updated == current) return@withWriteLock updated
                database.withTransaction { database.playlistDao().deleteByKeys(keys) }
                _playlist.value = updated
                updated
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportFailure("移除播放列表条目失败", e)
            _playlist.value
        }
    }

    suspend fun restorePlaylistItem(item: MediaItemData, index: Int): List<MediaItemData> {
        return try {
            withWriteLock(resetEpoch, _playlist.value) {
                val current = _playlist.value
                val updated = playlistWithRestoredItem(current, item, index)
                if (updated == current) return@withWriteLock updated
                database.withTransaction { database.playlistDao().upsertAll(listOf(toPlaylistEntity(item))) }
                _playlist.value = updated
                updated
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportFailure("恢复播放列表条目失败", e)
            _playlist.value
        }
    }

    suspend fun addPlaylistItem(item: MediaItemData): List<MediaItemData> {
        return try {
            withWriteLock(resetEpoch, _playlist.value) {
                val current = _playlist.value
                val updated = playlistWithExternalItem(current, item)
                if (updated == current) return@withWriteLock updated
                val key = mediaKey(item.uri).value
                val managed = managedFileFor(appContext, item.uri)?.takeIf { it.isFile }
                database.withTransaction {
                    database.playlistDao().upsertAll(listOf(toPlaylistEntity(item)))
                    if (managed != null) {
                        val file = ManagedFileEntity(key, managed.name, managed.length(), System.currentTimeMillis())
                        database.managedFileDao().upsertAll(listOf(file))
                    }
                }
                if (managed != null) managedFileNames = managedFileNames + managed.name
                _playlist.value = updated
                updated
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportFailure("添加播放列表条目失败", e)
            _playlist.value
        }
    }

    suspend fun updatePlaylistDuration(uri: Uri, duration: Long): List<MediaItemData> {
        return try {
            withWriteLock(resetEpoch, _playlist.value) {
                val current = _playlist.value
                val updated = playlistWithDuration(current, uri, duration)
                if (updated == current) return@withWriteLock updated
                val item = updated.firstOrNull { it.uri == uri } ?: return@withWriteLock updated
                val key = mediaKey(uri).value
                val progress = progressCache[key]
                database.withTransaction {
                    database.playlistDao().upsertAll(listOf(toPlaylistEntity(item)))
                    if (progress != null) {
                        val completed = progress.positionMs > 0 && duration > 0 &&
                            PlaybackProgressPolicy.isFinished(progress.positionMs, duration)
                        val newProgress = ProgressRecord(
                            positionMs = progress.positionMs,
                            durationMs = duration,
                            completed = completed,
                            updatedAt = System.currentTimeMillis(),
                        )
                        database.progressDao().upsertAll(
                            listOf(
                                PlaybackProgressEntity(
                                    mediaKey = key,
                                    positionMs = newProgress.positionMs,
                                    durationMs = newProgress.durationMs,
                                    completed = newProgress.completed,
                                    updatedAt = newProgress.updatedAt,
                                )
                            )
                        )
                        progressCache = progressCache + (key to newProgress)
                    }
                }
                _playlist.value = updated
                updated
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportFailure("更新条目时长失败", e)
            _playlist.value
        }
    }

    // ---------- 进度 ----------

    fun applyProgressUpdates(
        writes: Map<String, Long>,
        removes: Set<String> = emptySet(),
        onPersisted: (Boolean) -> Unit = {},
    ) {
        val positive = writes.entries
            .filter { it.value > 0L }
            .associate { mediaKey(it.key).value to it.value }
        val removeKeys = removes.mapTo(HashSet()) { mediaKey(it).value }
        if (positive.isEmpty() && removeKeys.isEmpty()) {
            onPersisted(true)
            return
        }
        // 在提交时固化代际：resetAllData 之后才排上队的旧写必须作废。
        val epoch = resetEpoch
        scope.launch { onPersisted(writeProgress(positive, removeKeys, epoch)) }
    }

    private suspend fun writeProgress(writes: Map<String, Long>, removeKeys: Set<String>, epoch: Long): Boolean {
        return try {
            // 数据重置已发生：丢弃旧写并按成功回报，避免上层无谓重试。
            withWriteLock(epoch, true) {
                val now = System.currentTimeMillis()
                val durations = _playlist.value.associate { mediaKey(it.uri).value to it.duration }
                val rows = writes.map { (key, value) ->
                    val duration = durations[key] ?: progressCache[key]?.durationMs ?: 0L
                    PlaybackProgressEntity(
                        mediaKey = key,
                        positionMs = value,
                        durationMs = duration,
                        completed = duration > 0L &&
                            PlaybackProgressPolicy.isFinished(value, duration),
                        updatedAt = now,
                    )
                }
                database.withTransaction {
                    for (chunk in removeKeys.chunked(SQLITE_SAFE_CHUNK)) {
                        database.progressDao().deleteByKeys(chunk)
                    }
                    if (rows.isNotEmpty()) database.progressDao().upsertAll(rows)
                }
                val next = progressCache.toMutableMap()
                for (key in removeKeys) next.remove(key)
                for ((mediaKey, positionMs, durationMs, completed, updatedAt) in rows) {
                    next[mediaKey] = ProgressRecord(
                        positionMs, durationMs, completed, updatedAt
                    )
                }
                progressCache = next
                true
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportFailure("播放进度落库失败", e)
            false
        }
    }

    // ---------- 上次播放项与缺失记录 ----------

    fun setLastItem(uri: String) {
        val key = mediaKey(uri).value
        val epoch = resetEpoch
        scope.launch {
            try {
                withWriteLock(epoch, Unit) {
                    database.withTransaction {
                        database.appStateDao().upsert(AppStateEntity(id = 1, lastPlayedKey = key))
                    }
                    lastPlayedCache = key
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportFailure("保存上次播放项失败", e)
            }
        }
    }

    fun recordMissing(uri: String) {
        val key = mediaKey(uri).value
        val epoch = resetEpoch
        scope.launch {
            try {
                withWriteLock(epoch, Unit) {
                    if (missingCache.containsKey(key)) return@withWriteLock
                    val info = MissingInfo(System.currentTimeMillis(), 0)
                    database.withTransaction {
                        database.missingRecordDao().upsertAll(
                            listOf(MissingRecordEntity(key, info.firstMissingMs, info.missCount))
                        )
                    }
                    missingCache = missingCache + (key to info)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                reportFailure("保存缺失记录失败", e)
            }
        }
    }

    suspend fun updateMissingRecords(
        missingUris: Collection<String>,
        observedUris: Collection<String>,
        removedUris: Collection<String> = emptySet(),
    ) {
        val missingKeys = missingUris.map { mediaKey(it).value }
        val observedKeys = observedUris.map { mediaKey(it).value }
        val removedKeys = removedUris.map { mediaKey(it).value }
        try {
            withWriteLock(resetEpoch, Unit) {
                val now = System.currentTimeMillis()
                val next = mergeMissingRecords(missingCache, missingKeys, observedKeys, removedKeys, now)
                if (next == missingCache) return@withWriteLock
                database.withTransaction {
                    database.missingRecordDao().clear()
                    if (next.isNotEmpty()) {
                        database.missingRecordDao().upsertAll(
                            next.map { (key, value) ->
                                MissingRecordEntity(key, value.firstMissingMs, value.missCount)
                            }
                        )
                    }
                }
                missingCache = next
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportFailure("更新缺失记录失败", e)
        }
    }

    // ---------- 受管副本 ----------

    /** 撤销窗口结束后解除不再被播放列表引用的受管副本登记并删除文件。 */
    suspend fun discardManagedFiles(uris: Collection<Uri>) {
        if (uris.isEmpty()) return
        val keys = uris.map { mediaKey(it).value }.distinct()
        val fileNames = try {
            withWriteLock(resetEpoch, emptyList()) {
                val referenced = _playlist.value.mapTo(HashSet()) { mediaKey(it.uri).value }
                val candidates = keys.filter { it !in referenced }.toSet()
                if (candidates.isEmpty()) return@withWriteLock emptyList()
                val rows = database.managedFileDao().getAll().filter { it.mediaKey in candidates }
                if (rows.isEmpty()) return@withWriteLock emptyList()
                database.withTransaction {
                    database.managedFileDao().deleteByKeys(rows.map { it.mediaKey })
                }
                val names = rows.map { it.fileName }
                managedFileNames = managedFileNames - names.toSet()
                names
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            reportFailure("解除受管副本登记失败", e)
            emptyList()
        }
        for (name in fileNames) {
            ExternalMediaStore.deleteManagedFile(appContext, name)
        }
    }

    // ---------- 工具 ----------

    /** 在写锁内执行 [block]；自 [epoch] 起发生过本地数据重置则丢弃并返回 [fallback]。 */
    private suspend fun <T> withWriteLock(epoch: Long, fallback: T, block: suspend () -> T): T =
        writeMutex.withLock { if (epoch != resetEpoch) fallback else block() }

    private fun reportFailure(message: String, error: Exception) {
        Log.e(TAG, message, error)
        writeFailureChannel.trySend(Unit)
    }

    private fun toMediaItem(entity: PlaylistItemEntity): MediaItemData =
        MediaItemData(entity.uri.toUri(), entity.title, entity.durationMs, entity.folder)

    private fun toPlaylistEntity(item: MediaItemData): PlaylistItemEntity =
        PlaylistItemEntity(
            mediaKey = mediaKey(item.uri).value,
            uri = item.uri.toString(),
            title = item.name,
            folder = item.folderKey,
            durationMs = item.duration,
        )

    companion object {
        /** 无法即时确认时的删除宽限期，避免瞬时不可用导致误删。 */
        const val MISSING_DELETE_GRACE_MS = 24 * 60 * 60 * 1000L

        private const val TAG = "MediaRepository"
        private const val SQLITE_SAFE_CHUNK = 500
        private const val PROGRESS_TTL_MS = 90L * 24 * 60 * 60 * 1000
    }
}

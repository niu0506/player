package io.github.niu0506.player

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.storage.StorageManager
import android.provider.BaseColumns
import android.provider.MediaStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// 应用入口、依赖容器与媒体库扫描协调（应用作用域执行查询、对账与清理判定）。

/** 应用入口：创建依赖容器并应用已保存主题。 */
class PlayerApp : Application() {
    internal lateinit var container: AppContainer
        private set

    private val storageScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ThemeController.applySaved(this)
        container.playerRepository.ensureLoaded()
        // 全新存储不兼容旧数据：一次性清掉旧数据库、旧偏好与旧副本目录。
        storageScope.launch { LegacyStorageCleanup.purgeIfNeeded(this@PlayerApp) }
    }
}

// 应用级依赖容器：组合仓库与跨 Activity 生命周期的协调器。
internal class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val playerRepository = MediaRepository(appContext)

    val playbackCoordinator = PlaybackCoordinator(
        deleteProgress = { uris ->
            playerRepository.applyProgressUpdates(emptyMap(), uris)
        }
    )

    val libraryResetCoordinator by lazy {
        LibraryResetCoordinator(playbackCoordinator, playerRepository)
    }

    val libraryScanCoordinator by lazy {
        LibraryScanCoordinator(appContext, playbackCoordinator, playerRepository)
    }
}

/** 一次扫描的终态；[silent] 区分启动/内容变化触发的静默扫描与用户手动扫描。 */
internal sealed interface ScanOutcome {
    val silent: Boolean

    data class Finished(
        val result: ScanReconcileResult,
        override val silent: Boolean,
        val changed: Boolean,
    ) : ScanOutcome

    data class Failed(override val silent: Boolean) : ScanOutcome
}

/** 媒体库扫描用例：应用作用域执行查询、缺失判定与原子对账，不被单个 Activity 生命周期取消。 */
internal class LibraryScanCoordinator(
    context: Context,
    private val playback: PlaybackCoordinator,
    private val repository: MediaRepository,
) {
    private val appContext = context.applicationContext
    private val scanner = MediaStoreScanner(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var scanJob: Job? = null
    private val activeScanJobs = mutableSetOf<Job>()
    private var manualScanJob: Job? = null
    private var rescanPending = false

    private val outcomeState = MutableStateFlow<ScanOutcome?>(null)
    val outcomes: StateFlow<ScanOutcome?> = outcomeState.asStateFlow()

    /** 取走尚未展示的扫描终态；界面不可见期间产生的终态会在重新 STARTED 后补展示。 */
    fun consumeOutcome(): ScanOutcome? {
        val current = outcomeState.value
        if (current != null) outcomeState.value = null
        return current
    }

    /** 启动或复用扫描；手动扫描排在已运行的静默扫描之后。 */
    fun startScan(silent: Boolean): Job {
        val running = scanJob?.takeIf { it.isActive }
        if (running != null && silent) {
            // 扫描期间的新变更不丢：当前扫描结束后补跑一轮静默扫描。
            rescanPending = true
            return running
        }
        if (!silent) {
            manualScanJob?.takeIf { it.isActive }?.let { return it }
        }
        val job = scope.launch {
            running?.join()
            if (!hasAnyMediaReadAccess(appContext, includePartial = true)) {
                // 不能让调用方永远等不到终态：界面可能已经先显示了扫描中。
                outcomeState.value = ScanOutcome.Failed(silent)
                return@launch
            }
            scanMediaInternal(silent)
        }
        activeScanJobs += job
        job.invokeOnCompletion {
            // 完成回调可能在任意线程，统一回主线程维护 Job 登记表。
            mainHandler.post {
                activeScanJobs -= job
                if (scanJob === job) scanJob = null
                if (manualScanJob === job) manualScanJob = null
                startPendingRescan()
            }
        }
        scanJob = job
        if (!silent) manualScanJob = job
        return job
    }

    /** 扫描全部落定后补跑被合并掉的静默扫描；期间若又有扫描在跑，会再次顺延。 */
    private fun startPendingRescan() {
        if (!rescanPending) return
        rescanPending = false
        startScan(silent = true)
    }

    fun cancelScans() {
        val jobs = activeScanJobs.toList()
        activeScanJobs.clear()
        jobs.forEach { it.cancel() }
        scanJob = null
        manualScanJob = null
        rescanPending = false
        // 取消的扫描不得在重置完成后补展示旧终态，把旧列表重新灌回界面/队列。
        outcomeState.value = null
    }

    private suspend fun scanMediaInternal(silent: Boolean) {
        val playlistSnapshot = repository.getPlaylist()
        val scanned = withContext(Dispatchers.IO) {
            scanner.queryVideos() to scanner.queryAudios()
        }
        val videos = scanned.first
        val audios = scanned.second
        val prune = withContext(Dispatchers.IO) {
            computePruneDeletedMedia(playlistSnapshot, videos, audios)
        }
        reconcileScanResult(videos, audios, silent, prune)
    }

    private suspend fun reconcileScanResult(
        scannedVideos: List<MediaItemData>?,
        scannedAudios: List<MediaItemData>?,
        silent: Boolean,
        prune: PruneCandidates,
    ) {
        if (scannedVideos == null && scannedAudios == null) {
            outcomeState.value = ScanOutcome.Failed(silent)
            return
        }
        playback.dropProgress(prune.removedUris)
        val before = repository.getPlaylist()
        val result = repository.applyScanResult(
            scannedVideos = scannedVideos,
            scannedAudios = scannedAudios,
            removedUris = prune.removedUris,
        ) ?: return // 扫描期间仓库已重置：结果作废，不再发布陈旧终态
        outcomeState.value = ScanOutcome.Finished(
            result = result,
            silent = silent,
            changed = result.playlist != before,
        )
    }

    /** 计算可删除条目：单条复核，无法确认时走宽限期。 */
    private suspend fun computePruneDeletedMedia(
        playlistSnapshot: List<MediaItemData>,
        scannedVideos: List<MediaItemData>?,
        scannedAudios: List<MediaItemData>?,
    ): PruneCandidates {
        if (scannedVideos == null && scannedAudios == null) {
            return PruneCandidates(emptySet(), emptySet(), emptySet())
        }
        val videoKeys = if (scannedVideos != null &&
            hasVideoReadAccess(appContext, includePartial = false)
        ) {
            scannedVideos.map { mediaKey(it.uri).value }.toSet()
        } else {
            null
        }
        val audioKeys = if (scannedAudios != null &&
            hasAudioReadAccess(appContext, includePartial = false)
        ) {
            scannedAudios.map { mediaKey(it.uri).value }.toSet()
        } else {
            null
        }
        // 有可移除卷未挂载时，既不能单条确认，也不能让宽限期到点删除：
        // 条目只是暂时不可见，等卷挂回后还要继续用。
        val volumesFullyMounted = externalVolumesFullyMounted()
        val candidates = decidePruneCandidates(
            playlistSnapshot = playlistSnapshot,
            videoKeys = videoKeys,
            audioKeys = audioKeys,
            videoPrefix = MediaStore.Video.Media.EXTERNAL_CONTENT_URI.toString(),
            audioPrefix = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI.toString(),
            canConfirmImmediately = volumesFullyMounted,
            missingInfo = repository::getMissingInfo,
            confirmedDeleted = ::isConfirmedDeleted,
            now = System.currentTimeMillis(),
            graceMs = MediaRepository.MISSING_DELETE_GRACE_MS,
            allowGraceDelete = volumesFullyMounted,
        )
        // 缺失记录更新是线程安全的，无变化不写库
        repository.updateMissingRecords(
            candidates.missingUris,
            candidates.observedUris,
            candidates.removedUris,
        )
        return candidates
    }

    /** 可移除卷是否全部挂载；有卷离线时禁用「单条查询后立即删除」，避免误删。 */
    private fun externalVolumesFullyMounted(): Boolean {
        val primaryState = Environment.getExternalStorageState()
        if (primaryState != Environment.MEDIA_MOUNTED &&
            primaryState != Environment.MEDIA_MOUNTED_READ_ONLY
        ) {
            return false
        }
        val storageManager = appContext.getSystemService(StorageManager::class.java) ?: return true
        // 用「当前 + 最近可用」卷，避免已卸载移除卷的条目被误判为可删除
        val volumes = storageManager.recentStorageVolumes
        return volumes.none { volume ->
            volume.isRemovable &&
                volume.state != Environment.MEDIA_MOUNTED &&
                volume.state != Environment.MEDIA_MOUNTED_READ_ONLY
        }
    }

    /** 单条精确查询：查不到行才算已删除；查询异常返回 false，交回保守判定。 */
    private fun isConfirmedDeleted(uri: Uri): Boolean = try {
        appContext.contentResolver.query(uri, arrayOf(BaseColumns._ID), null, null, null)
            ?.use { !it.moveToFirst() } ?: false
    } catch (_: Exception) {
        false
    }
}

@file:Suppress("CyclomaticComplexMethod", "LoopWithTooManyJumpStatements")
package io.github.niu0506.player

import android.net.Uri

// 播放列表扫描对账与缺失记录规则：纯函数，仓库与单测共用。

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
    // 按文件夹与文件名自然序重排（含本次新发现的条目）。
    val ordered = sortPlaylist(merged)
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

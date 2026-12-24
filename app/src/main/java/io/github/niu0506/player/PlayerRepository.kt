/** 数据层：媒体模型、MediaStore 扫描、排序与 Room 持久化。 */
package io.github.niu0506.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.BaseColumns
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.withTransaction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.Locale
import kotlin.time.Duration.Companion.milliseconds

/** 播放列表条目；[folderKey] 为空表示未分组（排序时置后）。 */
data class MediaItemData(
    val uri: Uri,
    val name: String,
    val duration: Long = 0L,
    val folderKey: String = "",
)

/** 媒体身份键：跨播放列表、进度、缺失记录、队列差分统一使用同一口径。 */
@JvmInline
internal value class MediaKey(val value: String)

/** 归一化 URI：去掉 query、末尾斜杠，并统一 MediaStore 外部卷写法。 */
internal fun mediaKey(uri: Uri): MediaKey = mediaKey(uri.toString())

internal fun mediaKey(uri: String): MediaKey {
    val withoutQuery = uri.substringBefore('?').trimEnd('/')
    // MediaStore 的 external 与 external_primary 是同一个外部卷的两种写法；不归一化
    // 会让同一文件在「扫描到的条目」与「外部打开传入的 URI」之间被当成两条。
    val externalPrefix = "content://${MediaStore.AUTHORITY}/external_primary/"
    val normalized = if (withoutQuery.startsWith(externalPrefix, ignoreCase = true)) {
        "content://${MediaStore.AUTHORITY}/external/" +
            withoutQuery.substring(externalPrefix.length)
    } else {
        withoutQuery
    }
    return MediaKey(normalized)
}

internal fun scanDisplayNameOrFallback(raw: String?, fallback: String): String =
    if (raw.isNullOrBlank()) fallback else raw

internal fun isExcludedAudioType(isRingtone: Int, isNotification: Int, isAlarm: Int): Boolean =
    isRingtone != 0 || isNotification != 0 || isAlarm != 0

/** 排除铃声、通知音、闹钟音、非音乐与录音；低版本 [isRecording] 传 0。 */
internal fun isExcludedAudioRow(
    isRingtone: Int,
    isNotification: Int,
    isAlarm: Int,
    isMusic: Int,
    isRecording: Int,
): Boolean =
    isExcludedAudioType(isRingtone, isNotification, isAlarm) ||
        isMusic == 0 ||
        isRecording != 0

internal fun findMediaItemIndexByUri(
    mediaItemCount: Int,
    uriAt: (Int) -> Uri?,
    target: Uri,
): Int {
    val key = mediaKey(target)
    return (0 until mediaItemCount).firstOrNull { index ->
        uriAt(index)?.let(::mediaKey) == key
    } ?: -1
}

/**
 * 按归一化 uri 在列表条目中定位；找不到返回 -1。
 *
 * 界面列表与适配器列表都要做这件事，归一化口径必须一致，因此只保留这一份实现。
 */
internal fun indexOfMediaUri(items: List<MediaItemData>, uri: String?): Int {
    if (uri == null) return -1
    val key = mediaKey(uri)
    return items.indexOfFirst { mediaKey(it.uri) == key }
}

internal fun folderKeyFromRelativePath(relativePath: String?): String =
    relativePath?.trim()?.trim('/')?.trim().orEmpty()

/** 低版本从绝对路径取父目录；存储根下转为相对路径。 */
internal fun folderKeyFromAbsolutePath(absolutePath: String?, storageRoot: String?): String {
    val path = absolutePath?.trim().orEmpty()
    if (path.isEmpty()) return ""
    val parent = path.substringBeforeLast('/', "")
    if (parent.isEmpty() || parent == "/") return ""
    val root = storageRoot?.trim()?.trimEnd('/').orEmpty()
    if (root.isNotEmpty() && (parent == root || parent.startsWith("$root/"))) {
        return parent.removePrefix(root).trim('/')
    }
    return parent.trimEnd('/')
}

/** 按数值比较数字段，避免前导零与溢出问题。 */
private fun compareDigitSegments(a: String, b: String): Int {
    val x = a.trimStart('0').ifEmpty { "0" }
    val y = b.trimStart('0').ifEmpty { "0" }
    val byLength = x.length.compareTo(y.length)
    return if (byLength != 0) byLength else x.compareTo(y)
}

/** 先忽略大小写比较，再按大小写敏感比较以保证全序。 */
private fun compareTextSegments(a: String, b: String): Int {
    val byIgnoreCase = a.compareTo(b, ignoreCase = true)
    return if (byIgnoreCase != 0) byIgnoreCase else a.compareTo(b)
}

// 中文数词：档位映射到十进制数值，使「第五季」「第八季」「第六季」按数值而非码位排序。
private val CHINESE_DIGIT_VALUES = mapOf(
    '零' to 0L, '〇' to 0L,
    '一' to 1L, '二' to 2L, '两' to 2L, '三' to 3L, '四' to 4L,
    '五' to 5L, '六' to 6L, '七' to 7L, '八' to 8L, '九' to 9L,
)

private val CHINESE_SMALL_UNITS = mapOf('十' to 10L, '百' to 100L, '千' to 1000L)

private const val CHINESE_WAN = 10_000L

private const val CHINESE_YI = 100_000_000L

/** 溢出时饱和到 Long.MAX_VALUE：数词再大也只会排在后面，不影响全序。 */
private fun satAdd(a: Long, b: Long): Long =
    try {
        Math.addExact(a, b)
    } catch (_: ArithmeticException) {
        Long.MAX_VALUE
    }

private fun satMul(a: Long, b: Long): Long =
    try {
        Math.multiplyExact(a, b)
    } catch (_: ArithmeticException) {
        Long.MAX_VALUE
    }

/** 中文数词字符：数字、小单位与「万 / 亿」。 */
internal fun isChineseNumeral(c: Char): Boolean =
    c in CHINESE_DIGIT_VALUES || c in CHINESE_SMALL_UNITS || c == '万' || c == '亿'

/**
 * 数词段的起始字符：阿拉伯数字、中文数字与小单位。
 *
 * 不含「万 / 亿」：「万妖图录传」这类标题以「万」开头，若把它当作数词起点，
 * 标题会被误判成数词段。单位只允许出现在数词段内部。
 */
private fun isNumberLead(c: Char): Boolean =
    c in '0'..'9' || c in CHINESE_DIGIT_VALUES || c in CHINESE_SMALL_UNITS

/**
 * 把中文数词解析成数值；含非数词字符时返回 null。
 *
 * 支持 `十一` / `一十一` 两种写法、`两` 与 `零 / 〇` 占位，以及 `万 / 亿` 分段；
 * 任一步溢出都饱和到 [Long.MAX_VALUE]，避免抛异常打断排序。
 */
internal fun parseChineseNumeral(text: String): Long? {
    if (text.isEmpty()) return null
    var result = 0L
    var section = 0L
    var number = 0L
    for (c in text) {
        val digit = CHINESE_DIGIT_VALUES[c]
        if (digit != null) {
            number = digit
            continue
        }
        val smallUnit = CHINESE_SMALL_UNITS[c]
        if (smallUnit != null) {
            // 「十一」省略了「一」，单位前没有数字时按 1 处理
            if (number == 0L) number = 1L
            section = satAdd(section, satMul(number, smallUnit))
            number = 0L
            continue
        }
        when (c) {
            '万' -> {
                section = satAdd(section, number)
                if (section == 0L) section = 1L
                result = satAdd(result, satMul(section, CHINESE_WAN))
                section = 0L
                number = 0L
            }

            '亿' -> {
                section = satAdd(section, number)
                if (section == 0L) section = 1L
                result = satMul(satAdd(result, section), CHINESE_YI)
                section = 0L
                number = 0L
            }

            else -> return null
        }
    }
    return satAdd(satAdd(result, section), number)
}

/** 从 [start] 起读取一段数词（阿拉伯数字段或中文数词段）的结束下标。 */
private fun numberRunEnd(text: String, start: Int): Int {
    var k = start
    if (text[k] in '0'..'9') {
        while (k < text.length && text[k] in '0'..'9') k++
    } else {
        while (k < text.length && isChineseNumeral(text[k])) k++
    }
    return k
}

/** 数词段归一化成无前导零的十进制串，两种写法（`5` 与 `五`）才能按同一把尺子比较。 */
private fun canonicalNumberRun(run: String): String? = when {
    run.isEmpty() -> null
    run[0] in '0'..'9' -> run.trimStart('0').ifEmpty { "0" }
    else -> parseChineseNumeral(run)?.toString()
}

private fun compareNumberRuns(a: String, b: String): Int {
    val x = canonicalNumberRun(a)
    val y = canonicalNumberRun(b)
    if (x == null || y == null) return compareTextSegments(a, b)
    return compareDigitSegments(x, y)
}

/**
 * 自然排序：数词段按数值比较，且排在文本段之前。
 *
 * 数词段既包括阿拉伯数字，也包括中文数词——`Character.isDigit` 对「五 / 六 / 八」
 * 一律返回 false，只按字符比较会把「第五季」排到「第八季」之后、「第六季」之前，
 * 所以中文季数必须先解析成数值再比较。
 */
internal fun naturalCompare(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (i < a.length && j < b.length) {
        val aIsNumber = isNumberLead(a[i])
        val bIsNumber = isNumberLead(b[j])
        if (aIsNumber != bIsNumber) return if (aIsNumber) -1 else 1

        val startA = i
        val startB = j
        val cmp = if (aIsNumber) {
            i = numberRunEnd(a, i)
            j = numberRunEnd(b, j)
            compareNumberRuns(a.substring(startA, i), b.substring(startB, j))
        } else {
            while (i < a.length && !isNumberLead(a[i])) i++
            while (j < b.length && !isNumberLead(b[j])) j++
            compareTextSegments(a.substring(startA, i), b.substring(startB, j))
        }
        if (cmp != 0) return cmp
    }
    if (a.length != b.length) return a.length.compareTo(b.length)
    return a.compareTo(b)
}

/**
 * 目录路径比较：按 `/` 分段后逐段自然序，段数少者视为前缀（先）。
 *
 * 直接用 String.compareTo 会把 `第10季` 排在 `第2季` 前面（'1' < '2'），
 * 所以文件夹分组也必须走自然序，否则「季」写在目录名上的剧集会倒序。
 */
internal fun compareFolderPath(a: String, b: String): Int {
    var i = 0
    var j = 0
    while (true) {
        val aDone = i >= a.length
        val bDone = j >= b.length
        if (aDone || bDone) {
            return when {
                aDone && bDone -> a.compareTo(b)
                aDone -> -1
                else -> 1
            }
        }
        val aEnd = a.indexOf('/', i).let { if (it < 0) a.length else it }
        val bEnd = b.indexOf('/', j).let { if (it < 0) b.length else it }
        val bySegment = naturalCompare(a.substring(i, aEnd), b.substring(j, bEnd))
        if (bySegment != 0) return bySegment
        i = aEnd + 1
        j = bEnd + 1
    }
}

/** 文件夹分组（未分组置后）→ 名称自然序 → URI 兜底。 */
internal fun comparePlaylistItems(a: MediaItemData, b: MediaItemData): Int {
    val aUngrouped = a.folderKey.isEmpty()
    val bUngrouped = b.folderKey.isEmpty()
    if (aUngrouped != bUngrouped) return if (aUngrouped) 1 else -1
    if (!aUngrouped) {
        val byFolder = compareFolderPath(a.folderKey, b.folderKey)
        if (byFolder != 0) return byFolder
    }
    val byName = naturalCompare(a.name, b.name)
    if (byName != 0) return byName
    return a.uri.toString().compareTo(b.uri.toString())
}

internal fun sortPlaylist(items: List<MediaItemData>): List<MediaItemData> =
    items.sortedWith(::comparePlaylistItems)

/**
 * 播放列表的权威排序模式。
 *
 * - [DEFAULT]：文件夹自然序（原有行为，唯一显示分组头的模式）。
 * - [NAME] / [DURATION]：跨文件夹的名称自然序 / 时长升序；它们会真实改变播放顺序。
 * - [MANUAL]：用户在播放队列中拖拽得到的自定义顺序；扫描只追加新项，不重排已有项。
 */
enum class PlaylistOrderMode {
    DEFAULT, NAME, DURATION, MANUAL;

    companion object {
        fun fromKey(raw: String?): PlaylistOrderMode =
            entries.firstOrNull { it.name == raw } ?: DEFAULT
    }
}

/** 按名称自然序排列（跨文件夹）；同名时用 URI 兜底保证全序。 */
internal fun sortPlaylistByName(items: List<MediaItemData>): List<MediaItemData> =
    items.sortedWith { a, b ->
        val byName = naturalCompare(a.name, b.name)
        if (byName != 0) byName else a.uri.toString().compareTo(b.uri.toString())
    }

/** 按时长从短到长排列（跨文件夹）；时长未知的排最后，同时长按名称自然序。 */
internal fun sortPlaylistByDuration(items: List<MediaItemData>): List<MediaItemData> =
    items.sortedWith { a, b ->
        val ad = if (a.duration > 0) a.duration else Long.MAX_VALUE
        val bd = if (b.duration > 0) b.duration else Long.MAX_VALUE
        val byDuration = ad.compareTo(bd)
        if (byDuration != 0) byDuration
        else {
            val byName = naturalCompare(a.name, b.name)
            if (byName != 0) byName else a.uri.toString().compareTo(b.uri.toString())
        }
    }

/** 按模式产出权威顺序；[PlaylistOrderMode.MANUAL] 原样保留既有顺序。 */
internal fun sortPlaylistForMode(
    items: List<MediaItemData>,
    mode: PlaylistOrderMode,
): List<MediaItemData> = when (mode) {
    PlaylistOrderMode.DEFAULT -> sortPlaylist(items)
    PlaylistOrderMode.NAME -> sortPlaylistByName(items)
    PlaylistOrderMode.DURATION -> sortPlaylistByDuration(items)
    PlaylistOrderMode.MANUAL -> items
}

/** 把 [fromIndex] 的条目移动到最终位置 [toIndex]；索引越界或原地移动时原样返回。 */
internal fun movePlaylistItem(
    items: List<MediaItemData>,
    fromIndex: Int,
    toIndex: Int,
): List<MediaItemData> {
    if (fromIndex !in items.indices || toIndex !in items.indices || fromIndex == toIndex) return items
    val moved = items.toMutableList()
    val item = moved.removeAt(fromIndex)
    moved.add(toIndex, item)
    return moved
}

/** 按归一化 URI 定位后移动；任一 key 不存在或指向同一条时原样返回。 */
internal fun movePlaylistItemByKey(
    items: List<MediaItemData>,
    fromKey: String,
    toKey: String,
): List<MediaItemData> {
    val from = items.indexOfFirst { mediaKey(it.uri).value == mediaKey(fromKey).value }
    val to = items.indexOfFirst { mediaKey(it.uri).value == mediaKey(toKey).value }
    if (from < 0 || to < 0 || from == to) return items
    return movePlaylistItem(items, from, to)
}

/** 从播放列表移除指定 URI（按归一化口径匹配）。 */
internal fun playlistWithoutUri(
    items: List<MediaItemData>,
    uri: Uri,
): List<MediaItemData> {
    val key = mediaKey(uri)
    return items.filterNot { mediaKey(it.uri) == key }
}

/** 批量移除：按归一化口径匹配，不存在的 key 被忽略。 */
internal fun playlistWithoutUris(
    items: List<MediaItemData>,
    uris: Collection<String>,
): List<MediaItemData> {
    if (uris.isEmpty()) return items
    val keys = uris.mapTo(HashSet()) { mediaKey(it).value }
    return items.filterNot { mediaKey(it.uri).value in keys }
}

/** 撤销删除：仅在当前列表不存在同一 URI 时插回原位置。 */
internal fun playlistWithRestoredItem(
    items: List<MediaItemData>,
    item: MediaItemData,
    index: Int,
): List<MediaItemData> {
    if (indexOfMediaUri(items, item.uri.toString()) >= 0) return items
    val restored = items.toMutableList()
    restored.add(index.coerceIn(0, restored.size), item)
    return restored
}

/** 外部来源入列：已存在则保持不动，否则按统一排序规则插入。 */
internal fun playlistWithExternalItem(
    items: List<MediaItemData>,
    item: MediaItemData,
    orderMode: PlaylistOrderMode = PlaylistOrderMode.DEFAULT,
): List<MediaItemData> {
    if (indexOfMediaUri(items, item.uri.toString()) >= 0) return items
    if (orderMode == PlaylistOrderMode.MANUAL) return items + item
    return sortPlaylistForMode(items + item, orderMode)
}

/** 更新单条时长；按原始 Uri 精确定位，与数据库更新口径保持一致。 */
internal fun playlistWithDuration(
    items: List<MediaItemData>,
    uri: Uri,
    duration: Long,
): List<MediaItemData> {
    var changed = false
    val updated = items.map { item ->
        if (item.uri == uri && item.duration != duration) {
            changed = true
            item.copy(duration = duration)
        } else {
            item
        }
    }
    return if (changed) updated else items
}

/**
 * 把播放列表折叠成「归一化 uri → 时长」索引，只保留正时长。
 *
 * 归一化口径与列表去重、扫描匹配一致；同一 key 出现多次时保留先出现的那个。
 */
internal fun playlistDurationIndex(items: List<MediaItemData>): Map<String, Long> {
    val index = LinkedHashMap<String, Long>(items.size)
    // 解构顺序与 MediaItemData 的声明顺序一致：uri / name / duration / folderKey
    for ((uri, _, duration) in items) {
        if (duration > 0) index.putIfAbsent(mediaKey(uri.toString()).value, duration)
    }
    return index
}

/** 按归一化 uri 在 [index] 里查列表时长；没有记录返回 0。 */
internal fun playlistDurationFor(index: Map<String, Long>, uri: String?): Long =
    uri?.let { index[mediaKey(it).value] } ?: 0L

/** 合并数据库与扫描结果，按 URI 去重且数据库顺序优先。 */
internal fun mergePlaylistOnLoad(
    stored: List<MediaItemData>,
    scanned: List<MediaItemData>
): List<MediaItemData> {
    val result = ArrayList<MediaItemData>(stored.size + scanned.size)
    val seen = HashSet<String>(stored.size + scanned.size)
    for (item in stored) {
        if (seen.add(mediaKey(item.uri).value)) result.add(item)
    }
    for (item in scanned) {
        if (seen.add(mediaKey(item.uri).value)) result.add(item)
    }
    return result
}

/** 在锁内重试；最终失败回调 [onFinalFailure] 并返回 null。 */
internal suspend fun <T> withOrderedRetry(
    mutex: Mutex,
    maxAttempts: Int,
    retryDelayMs: Long,
    onFinalFailure: (Exception) -> Unit = {},
    block: suspend () -> T
): T? = mutex.withLock {
    repeat(maxAttempts) { attempt ->
        try {
            return@withLock block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (attempt == maxAttempts - 1) {
                onFinalFailure(e)
                return@withLock null
            }
            delay(retryDelayMs.milliseconds)
        }
    }
    null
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
    // 默认 / 名称 / 时长模式按对应规则重排（默认模式与原有行为完全一致）。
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

/** 格式化为 `mm:ss` 或 `h:mm:ss`。 */
fun formatTime(ms: Long): String {
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = totalSec % 3600 / 60
    val s = totalSec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

/** MediaStore 扫描器：API 29+ 用 RELATIVE_PATH 分组，低版本用 DATA 父目录。 */
class MediaStoreScanner(private val context: Context) {

    private companion object {
        const val TAG = "MediaStoreScanner"

        val AUDIO_TYPE_COLUMNS = arrayOf(
            MediaStore.Audio.Media.IS_RINGTONE,
            MediaStore.Audio.Media.IS_NOTIFICATION,
            MediaStore.Audio.Media.IS_ALARM,
            MediaStore.Audio.Media.IS_MUSIC,
        ) + if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            // IS_RECORDING 仅 API 31+ 存在
            arrayOf(MediaStore.Audio.Media.IS_RECORDING)
        } else {
            emptyArray()
        }
    }

    fun queryVideos(): List<MediaItemData>? = query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI)

    fun queryAudios(): List<MediaItemData>? = query(
        contentUri = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
        extraColumns = AUDIO_TYPE_COLUMNS,
        includeRow = ::shouldIncludeAudioRow,
    )

    /** 文件夹分组列：API 29+ 用 RELATIVE_PATH，否则用 DATA。 */
    @Suppress("DEPRECATION")
    private val folderColumn: String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.MediaColumns.RELATIVE_PATH
        } else {
            MediaStore.MediaColumns.DATA
        }

    @Suppress("DEPRECATION")
    private val storageRoot: String? =
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Environment.getExternalStorageDirectory()?.absolutePath
        } else {
            null
        }

    @Suppress("InlinedApi") // DURATION 常量 API 29+，但为编译期内联字符串，低版本可安全使用
    private fun query(
        contentUri: Uri,
        extraColumns: Array<String> = emptyArray(),
        includeRow: (Cursor) -> Boolean = { true },
    ): List<MediaItemData>? {
        val items = mutableListOf<MediaItemData>()
        val projection = arrayOf(
            BaseColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DURATION,
            folderColumn
        ) + extraColumns
        return try {
            val cursor = context.contentResolver.query(
                contentUri, projection, null, null, null
            ) ?: return null
            cursor.use {
                val idIdx = it.getColumnIndexOrThrow(BaseColumns._ID)
                val nameIdx = it.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val durIdx = it.getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION)
                val folderIdx = it.getColumnIndex(folderColumn)
                while (it.moveToNext()) {
                    if (!includeRow(it)) continue
                    val id = it.getLong(idIdx)
                    // DISPLAY_NAME 可能为 null，按行兜底以免整次扫描失败
                    val name = scanDisplayNameOrFallback(
                        it.getString(nameIdx),
                        context.getString(R.string.unknown_file),
                    )
                    val duration = it.getLong(durIdx)
                    items.add(
                        MediaItemData(
                            Uri.withAppendedPath(contentUri, id.toString()),
                            name,
                            duration,
                            folderKeyOf(it, folderIdx)
                        )
                    )
                }
            }
            items
        } catch (e: Exception) {
            Log.e(TAG, "查询媒体库失败: $contentUri", e)
            null
        }
    }

    @Suppress("InlinedApi") // IS_RECORDING 常量 API 31+，但为编译期内联字符串，低版本安全
    private fun shouldIncludeAudioRow(cursor: Cursor): Boolean = !isExcludedAudioRow(
        isRingtone = cursor.getIntOrZero(MediaStore.Audio.Media.IS_RINGTONE),
        isNotification = cursor.getIntOrZero(MediaStore.Audio.Media.IS_NOTIFICATION),
        isAlarm = cursor.getIntOrZero(MediaStore.Audio.Media.IS_ALARM),
        isMusic = cursor.getIntOrZero(MediaStore.Audio.Media.IS_MUSIC),
        isRecording = cursor.getIntOrZero(MediaStore.Audio.Media.IS_RECORDING),
    )

    private fun Cursor.getIntOrZero(column: String): Int {
        val index = getColumnIndex(column)
        return if (index >= 0 && !isNull(index)) getInt(index) else 0
    }

    private fun folderKeyOf(cursor: Cursor, folderIdx: Int): String {
        if (folderIdx < 0) return ""
        return runCatching {
            val raw = cursor.getString(folderIdx) ?: return@runCatching ""
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                folderKeyFromRelativePath(raw)
            } else {
                folderKeyFromAbsolutePath(raw, storageRoot)
            }
        }.getOrDefault("")
    }

}

/** 是否拥有媒体读取权限；[includePartial] 允许 API 34+ 的「选中项」授权。 */
fun hasMediaReadAccess(context: Context, permission: String, includePartial: Boolean): Boolean {
    if (Build.VERSION.SDK_INT < 33) {
        return isPermissionGranted(context, android.Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    return isPermissionGranted(context, permission) ||
        (includePartial && Build.VERSION.SDK_INT >= 34 &&
            isPermissionGranted(context, android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED))
}

@SuppressLint("InlinedApi")
fun hasVideoReadAccess(context: Context, includePartial: Boolean): Boolean =
    hasMediaReadAccess(context, android.Manifest.permission.READ_MEDIA_VIDEO, includePartial)

@SuppressLint("InlinedApi")
fun hasAudioReadAccess(context: Context, includePartial: Boolean): Boolean =
    hasMediaReadAccess(context, android.Manifest.permission.READ_MEDIA_AUDIO, includePartial)

fun hasAnyMediaReadAccess(context: Context, includePartial: Boolean): Boolean =
    hasVideoReadAccess(context, includePartial) || hasAudioReadAccess(context, includePartial)

private fun isPermissionGranted(context: Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

@Entity(tableName = "playlist")
data class PlaylistItemEntity(
    @PrimaryKey val uri: String,
    val name: String,
    val duration: Long,
    val sortOrder: Int,
    val folder: String = "",
)

@Entity(tableName = "progress")
data class ProgressEntity(
    @PrimaryKey val uri: String,
    val positionMs: Long,
)

@Entity(tableName = "kv")
data class KvEntity(
    @PrimaryKey @ColumnInfo(name = "key") val key: String,
    val value: String?,
)

@Dao
interface PlaylistDao {
    @Query("SELECT * FROM playlist ORDER BY sortOrder ASC")
    suspend fun getAll(): List<PlaylistItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(items: List<PlaylistItemEntity>)

    @Query("DELETE FROM playlist")
    suspend fun clear()

    /** 整体替换：先清空再插入（调用方已开启事务）。 */
    suspend fun replaceAll(items: List<PlaylistItemEntity>) {
        clear()
        insertAll(items)
    }
}

@Dao
interface ProgressDao {
    @Query("SELECT * FROM progress")
    suspend fun getAll(): List<ProgressEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<ProgressEntity>)

    @Query("DELETE FROM progress WHERE uri IN (:uris)")
    suspend fun deleteAll(uris: Set<String>)

    @Query("DELETE FROM progress")
    suspend fun clear()
}

@Dao
interface KvDao {
    @Query("SELECT value FROM kv WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(entry: KvEntity)
}

/** Room 数据库：表结构变更时由破坏性迁移直接重建。 */
@Database(
    entities = [PlaylistItemEntity::class, ProgressEntity::class, KvEntity::class],
    version = 3,
    exportSchema = false,
)
abstract class PlayerDatabase : RoomDatabase() {
    abstract fun playlistDao(): PlaylistDao
    abstract fun progressDao(): ProgressDao
    abstract fun kvDao(): KvDao
}

/** 全局仓库：内存状态为权威读取源，写库串行执行。 */
object PlayerRepository {
    private const val TAG = "PlayerRepository"
    private const val DB_NAME = "player.db"

    private const val PROGRESS_DELETE_CHUNK = 500

    private const val KEY_MISSING_URIS = "missingUris"

    /** 无法即时确认时的删除宽限期，避免瞬时不可用导致误删。 */
    internal const val MISSING_DELETE_GRACE_MS = 24 * 60 * 60 * 1000L

    private const val KEY_LAST_ITEM = "lastItem"

    private const val KEY_ORDER_MODE = "playlistOrderMode"

    /** 单线程 IO 作用域，保证写库按提交顺序串行。 */
    private val persistScope =
        CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    private val writeMutex = Mutex()

    private val writeFailureChannel = Channel<Unit>(Channel.CONFLATED)
    val writeFailures: Flow<Unit> = writeFailureChannel.receiveAsFlow()

    private val stateLock = Any()

    @Volatile
    private var db: PlayerDatabase? = null
    private var loadJob: Deferred<Unit>? = null
    private val loadLock = Any()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var lastLoadAttemptMs = 0L

    @Volatile
    private var resetting = false

    /** 写代际：重置时自增；旧代际的写任务会在提交前被丢弃。 */
    @Volatile
    private var writeGeneration = 0L

    private val DB_SIDECAR_SUFFIXES = arrayOf("", "-wal", "-shm", "-journal")

    private const val LOAD_RETRY_COOLDOWN_MS = 30_000L

    private const val PERSIST_MAX_ATTEMPTS = 2

    private const val PERSIST_RETRY_DELAY_MS = 200L

    @Volatile
    private var playlistState: List<MediaItemData> = emptyList()

    @Volatile
    private var progressState: Map<String, Long> = emptyMap()

    @Volatile
    private var lastItemState: String? = null

    @Volatile
    private var missingState: Map<String, MissingInfo> = emptyMap()

    @Volatile
    private var orderModeState: PlaylistOrderMode = PlaylistOrderMode.DEFAULT

    /**
     * 加载完成前用户选择的排序模式。
     *
     * 加载期间排序/拖拽会先改内存草稿；[openAndLoad] 合并草稿时优先采用它，
     * 避免被数据库里的旧模式覆盖。成功加载后清空（受 [stateLock] 保护）。
     */
    private var pendingOrderMode: PlaylistOrderMode? = null

    @Volatile
    private var loadSucceeded = false

    fun ensureLoaded(context: Context) {
        synchronized(loadLock) {
            if (appContext == null) appContext = context.applicationContext
            if (resetting) return
            val running = loadJob?.isCompleted == false
            if (!running && !loadSucceeded) restartLoadLocked()
        }
    }

    suspend fun awaitLoaded(context: Context): Boolean {
        ensureLoaded(context)
        val job = synchronized(loadLock) { loadJob } ?: return false
        val failure = job.awaitOrNull() ?: return true
        Log.e(TAG, "数据库加载失败", failure)
        synchronized(loadLock) {
            if (loadJob === job && !loadSucceeded) {
                synchronized(stateLock) { clearNonPlaylistMemoryStateLocked() }
            }
        }
        return loadSucceeded
    }

    fun getPlaylist(): List<MediaItemData> = playlistState

    /** 当前权威排序模式；UI 展示排序名称与分组时读取。 */
    fun getPlaylistOrderMode(): PlaylistOrderMode = orderModeState


    /** 清空内存状态；调用方需持有 [stateLock]。 */
    private fun clearMemoryStateLocked() {
        publishPlaylistLocked(emptyList())
        orderModeState = PlaylistOrderMode.DEFAULT
        pendingOrderMode = null
        clearNonPlaylistMemoryStateLocked()
    }

    /** 清空进度等附属状态但保留播放列表草稿，供加载失败后重试合并。 */
    private fun clearNonPlaylistMemoryStateLocked() {
        progressState = emptyMap()
        lastItemState = null
        missingState = emptyMap()
    }

    private fun publishPlaylistLocked(items: List<MediaItemData>): List<MediaItemData> {
        playlistState = items
        return items
    }

    suspend fun resetAllData(context: Context): Boolean = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        synchronized(loadLock) {
            appContext = appCtx
            resetting = true
            // 推进代际，使在途写任务在提交前放弃
            writeGeneration++
        }
        try {
            // 等当前加载结束再关闭数据库
            synchronized(loadLock) { loadJob }?.join()
            val reset = writeMutex.withLock {
                synchronized(loadLock) {
                    loadJob = null
                    loadSucceeded = false
                    closeDb("关闭数据库失败")
                    synchronized(stateLock) { clearMemoryStateLocked() }
                }
                val dbFile = appCtx.getDatabasePath(DB_NAME)
                if (!deleteDatabaseFiles(appCtx, dbFile)) {
                    Log.e(TAG, "重置失败：数据库文件仍存在")
                    false
                } else {
                    synchronized(loadLock) {
                        lastLoadAttemptMs = 0L
                        restartLoadLocked()
                    }
                    true
                }
            }
            if (!reset) return@withContext false
            val job = synchronized(loadLock) { loadJob } ?: return@withContext false
            job.awaitOrNull() == null && loadSucceeded
        } finally {
            synchronized(loadLock) { resetting = false }
        }
    }

    fun getProgress(uri: String): Long? = progressState[mediaKey(uri).value]

    fun getLastItem(): String? = lastItemState

    /** 批量应用进度变更（0 不覆盖旧值）；[onPersisted] 报告落盘结果。 */
    fun applyProgressUpdates(
        writes: Map<String, Long>,
        removes: Set<String> = emptySet(),
        onPersisted: (Boolean) -> Unit = {}
    ) {
        // 0 不覆盖旧值：内存与数据库共用同一次过滤
        val validWrites = buildMap {
            for ((uri, positionMs) in writes) {
                if (positionMs > 0) put(mediaKey(uri).value, positionMs)
            }
        }
        val removesSnapshot = removes.mapTo(HashSet()) { mediaKey(it).value }
        if (validWrites.isEmpty() && removesSnapshot.isEmpty()) {
            onPersisted(true)
            return
        }
        dispatchWrite(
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
        val generation = synchronized(loadLock) {
            if (resetting) return PlaylistUpdate(playlistState, changed = false)
            writeGeneration
        }
        val update = synchronized(stateLock) {
            if (writeGeneration != generation) {
                return PlaylistUpdate(playlistState, changed = false)
            }
            val previous = playlistState
            // 兜底去重，避免主键冲突写出脏数据
            val candidate = transform(previous).distinctBy { mediaKey(it.uri) }
            if (candidate == previous) {
                PlaylistUpdate(previous, changed = false)
            } else {
                publishPlaylistLocked(candidate)
                PlaylistUpdate(candidate, changed = true)
            }
        }
        if (update.changed) enqueuePlaylistPersist()
        return update
    }

    /** 落盘任务总是读取执行时的最新内存列表，天然合并连续编辑。 */
    private fun enqueuePlaylistPersist() {
        dispatchWrite(
            memPart = {},
            dbPart = {
                val snapshot = playlistState
                playlistDao().replaceAll(playlistEntities(snapshot))
            }
        )
    }

    private fun playlistEntities(items: List<MediaItemData>): List<PlaylistItemEntity> =
        items.mapIndexed { i, it ->
            PlaylistItemEntity(it.uri.toString(), it.name, it.duration, i, it.folderKey)
        }

    /** 扫描对账：基于当前权威列表原子合并，并返回本次增删结果。 */
    internal fun applyScanResult(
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
     * 队列拖拽落位：把 [fromIndex] 的条目移动到最终位置 [toIndex]，并把顺序模式切到自定义。
     * 只在真正发生移动时切换模式；外部重置期间调用为空操作。
     */
    fun movePlaylistItem(fromIndex: Int, toIndex: Int): List<MediaItemData> {
        var switchedToManual = false
        val update = mutatePlaylistState { current ->
            val moved = movePlaylistItem(current, fromIndex, toIndex)
            if (moved !== current && orderModeState != PlaylistOrderMode.MANUAL) {
                orderModeState = PlaylistOrderMode.MANUAL
                if (!loadSucceeded) pendingOrderMode = PlaylistOrderMode.MANUAL
                switchedToManual = true
            }
            moved
        }
        if (switchedToManual) persistOrderMode(PlaylistOrderMode.MANUAL)
        return update.playlist
    }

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
                if (!loadSucceeded) pendingOrderMode = PlaylistOrderMode.MANUAL
                switchedToManual = true
            }
            moved
        }
        if (switchedToManual) persistOrderMode(PlaylistOrderMode.MANUAL)
        return update.playlist
    }

    /** 切换排序模式并立即重排权威列表；自定义顺序被覆盖前由界面确认。 */
    fun setPlaylistOrder(mode: PlaylistOrderMode): List<MediaItemData> {
        val previous = orderModeState
        val update = mutatePlaylistState { current ->
            orderModeState = mode
            if (!loadSucceeded) pendingOrderMode = mode
            sortPlaylistForMode(current, mode)
        }
        if (orderModeState == mode && (previous != mode || update.changed)) {
            persistOrderMode(mode)
        }
        return update.playlist
    }

    private fun persistOrderMode(mode: PlaylistOrderMode) {
        dispatchWrite(
            memPart = {},
            dbPart = { kvDao().put(KvEntity(KEY_ORDER_MODE, mode.name)) },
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

    fun setLastItem(uri: String) {
        val key = mediaKey(uri).value
        dispatchWrite(
            memPart = { lastItemState = key },
            dbPart = { kvDao().put(KvEntity(KEY_LAST_ITEM, key)) }
        )
    }

    internal fun getMissingInfo(uri: String): MissingInfo? = missingState[mediaKey(uri).value]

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
        if (loadSucceeded) {
            val snapshot = synchronized(stateLock) {
                // 重置期间不再写入，避免清空后又被加回内存
                if (resetting) return
                val newState = transform(missingState)
                if (newState == missingState) return
                missingState = newState
                newState
            }
            dispatchWrite(
                memPart = {},
                dbPart = { kvDao().put(KvEntity(KEY_MISSING_URIS, encodeMissingJson(snapshot))) },
            )
            return
        }
        // 加载尚未完成：延后到加载结束后，在库中加载出的状态上应用。
        // 若同步改内存，openAndLoad 会用库值覆盖它，随后排队的写任务还会把库里的
        // 缺失记录覆盖成加载前的旧快照。
        var snapshot: Map<String, MissingInfo>? = null
        dispatchWrite(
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
        )
    }

    /** 等待任务：成功返回 null，普通异常返回，取消异常继续抛出。 */
    private suspend fun Deferred<Unit>.awaitOrNull(): Exception? = try {
        await()
        null
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        e
    }

    private fun dispatchWrite(
        memPart: () -> Unit,
        dbPart: suspend PlayerDatabase.() -> Unit,
        onComplete: (Boolean) -> Unit = {}
    ) {
        // 重置开始后的写入一律丢弃
        val snapshot = synchronized(loadLock) {
            if (resetting) null else loadJob to writeGeneration
        } ?: run {
            Log.w(TAG, "仓库正在重置，丢弃一次写任务")
            onComplete(false)
            return
        }
        val job = snapshot.first
        val generation = snapshot.second
        if (job == null) {
            Log.w(TAG, "仓库尚未初始化，丢弃一次写任务")
            onComplete(false)
            return
        }
        if (loadSucceeded) {
            persistScope.launch {
                if (!applyMemoryPart(generation, memPart)) {
                    Log.w(TAG, "仓库已重置，丢弃一次写任务")
                    onComplete(false)
                    return@launch
                }
                onComplete(persist(dbPart, generation))
            }
        } else {
            persistScope.launch {
                val failure = job.awaitOrNull()
                // 等待期间已重置：本次写入作废
                if (writeGeneration != generation) {
                    Log.w(TAG, "仓库已重置，丢弃一次写任务")
                    onComplete(false)
                    return@launch
                }
                if (failure != null && !reloadAfterFailure(generation)) {
                    Log.e(TAG, "数据库加载失败且重试未成功，本次写入未落盘")
                    onComplete(false)
                    return@launch
                }
                if (!applyMemoryPart(generation, memPart)) {
                    Log.w(TAG, "仓库已重置，丢弃一次写任务")
                    onComplete(false)
                    return@launch
                }
                onComplete(persist(dbPart, generation))
            }
        }
    }

    private fun applyMemoryPart(generation: Long, memPart: () -> Unit): Boolean =
        synchronized(stateLock) {
            if (writeGeneration != generation) {
                false
            } else {
                memPart()
                true
            }
        }

    private suspend fun reloadAfterFailure(generation: Long): Boolean {
        val job = synchronized(loadLock) {
            // 重置期间/重置之后不重新加载，交由 resetAllData 自己启动新库
            if (writeGeneration != generation || resetting) return false
            if (loadSucceeded) return true
            val running = loadJob?.isCompleted == false
            if (!running && nowMs() - lastLoadAttemptMs >= LOAD_RETRY_COOLDOWN_MS) {
                restartLoadLocked()
            }
            loadJob
        } ?: return false
        return job.awaitOrNull() == null
    }

    private fun closeDb(logMessage: String? = null) {
        try {
            db?.close()
        } catch (e: Exception) {
            if (logMessage != null) Log.w(TAG, logMessage, e)
        }
        db = null
    }

    private fun deleteDatabaseFiles(appCtx: Context, dbFile: File): Boolean {
        val deleted = try {
            appCtx.deleteDatabase(DB_NAME)
        } catch (e: Exception) {
            Log.e(TAG, "删除数据库失败", e)
            false
        }
        if (!deleted) {
            for (suffix in DB_SIDECAR_SUFFIXES) {
                File(dbFile.path + suffix).delete()
            }
        }
        return !dbFile.exists()
    }

    /** 重启加载（调用方持有 loadLock）。 */
    private fun restartLoadLocked() {
        val ctx = appContext ?: return
        loadJob = null
        loadSucceeded = false
        lastLoadAttemptMs = nowMs()
        loadJob = persistScope.async {
            // 关闭旧句柄与写任务排在同一个单并发 scope 上，才能保证不会关掉正在写入的句柄。
            // 调用 restartLoadLocked 的可能是主线程，不能在这里直接 close。
            closeDb()
            openAndLoad(ctx)
        }
    }

    private fun nowMs(): Long = System.nanoTime() / 1_000_000

    /** 写锁内事务落盘；重试保持顺序。 */
    private suspend fun persist(
        block: suspend PlayerDatabase.() -> Unit,
        generation: Long,
    ): Boolean {
        // 等锁前先快速判断，避免为已作废的写任务排队
        if (writeGeneration != generation) return false
        val result = withOrderedRetry(
            mutex = writeMutex,
            maxAttempts = PERSIST_MAX_ATTEMPTS,
            retryDelayMs = PERSIST_RETRY_DELAY_MS,
            onFinalFailure = { e ->
                Log.e(TAG, "数据库写入 $PERSIST_MAX_ATTEMPTS 次失败，本次变更未落盘", e)
                writeFailureChannel.trySend(Unit)
            }
        ) {
            // 拿锁后再次核对代际，避免向重建后的库写旧数据
            if (writeGeneration != generation) return@withOrderedRetry false
            // 锁内读取：句柄的关闭同样排在 persistScope 上（见 restartLoadLocked），
            // 拿锁后读到的句柄不会在本次事务期间被关掉
            val database = db ?: error("数据库尚未初始化")
            database.withTransaction { database.block() }
            true
        }
        return result == true
    }

    private suspend fun openAndLoad(appCtx: Context) {
        val database = Room.databaseBuilder(appCtx, PlayerDatabase::class.java, DB_NAME)
            .fallbackToDestructiveMigration(dropAllTables = true)
            .build()
        db = database
        val storedPlaylist = database.playlistDao().getAll().map {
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

        val (mergedPlaylist, effectiveOrderMode) = synchronized(stateLock) {
            val draft = playlistState
            // 加载完成前用户选择的排序模式优先于数据库里的旧模式。
            val mode = pendingOrderMode ?: orderMode
            // 加载失败期间用户扫描/外链打开产生的内存草稿需保留，并按当前顺序模式重排。
            // 自定义顺序必须原样保留数据库里的顺序，不能在启动时被自然序冲掉。
            val merged = if (draft.isEmpty()) {
                if (mode == PlaylistOrderMode.MANUAL) storedPlaylist
                else sortPlaylistForMode(storedPlaylist, mode)
            } else {
                val combined = mergePlaylistOnLoad(storedPlaylist, draft)
                if (mode == PlaylistOrderMode.MANUAL) combined
                else sortPlaylistForMode(combined, mode)
            }
            orderModeState = mode
            publishPlaylistLocked(merged)
            progressState = progress
            lastItemState = lastItem
            missingState = missing
            merged to mode
        }
        // 加载期间的排序选择要一并落库，避免内存已切换而数据库仍是旧模式。
        if (effectiveOrderMode != orderMode) {
            database.kvDao().put(KvEntity(KEY_ORDER_MODE, effectiveOrderMode.name))
        }
        // 草稿或旧排序规则产生的新顺序直接随本次加载补写，避免只停留在内存。
        if (mergedPlaylist != storedPlaylist) {
            database.playlistDao().replaceAll(playlistEntities(mergedPlaylist))
        }
        synchronized(stateLock) {
            // 本次加载已合并加载前的排序选择；加载窗口内新设置的模式已在内存生效并排队落盘。
            pendingOrderMode = null
            loadSucceeded = true
        }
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
    for ((k, v) in writes) {
        if (v > 0) merged[k] = v
    }
    return merged
}

internal data class MissingInfo(
    val firstMissingMs: Long,
    val missCount: Int,
)

/** 把旧库中以原始 URI 存储的进度归并到统一 MediaKey；别名冲突取最大进度。 */
internal fun canonicalizeProgressMap(raw: Map<String, Long>): Map<String, Long> {
    val canonical = LinkedHashMap<String, Long>(raw.size)
    for ((uri, positionMs) in raw) {
        val key = mediaKey(uri).value
        val previous = canonical[key]
        canonical[key] = if (previous == null) positionMs else maxOf(previous, positionMs)
    }
    return canonical
}

/** 缺失记录同样按 MediaKey 归并：首次缺失取更早时间，未见次数取更大值。 */
internal fun canonicalizeMissingMap(
    raw: Map<String, MissingInfo>
): Map<String, MissingInfo> {
    val canonical = LinkedHashMap<String, MissingInfo>(raw.size)
    for ((uri, info) in raw) {
        val key = mediaKey(uri).value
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
    for ((uri, info) in map) {
        obj.put(
            uri,
            JSONObject()
                .put("first", info.firstMissingMs)
                .put("count", info.missCount)
        )
    }
    return obj.toString()
}

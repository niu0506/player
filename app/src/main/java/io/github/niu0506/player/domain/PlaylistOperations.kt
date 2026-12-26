// 播放列表纯逻辑：自然排序、顺序模式、增删改与增量落盘差异。
package io.github.niu0506.player.domain

import android.net.Uri
import io.github.niu0506.player.data.PlaylistItemEntity
import io.github.niu0506.player.data.indexOfMediaUri
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.model.mediaKey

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

/**
 * 自然排序：数词段按数值比较，且排在文本段之前。
 *
 * 数词段既包括阿拉伯数字，也包括中文数词——`Character.isDigit` 对「五 / 六 / 八」
 * 一律返回 false，只按字符比较会把「第五季」排到「第八季」之后、「第六季」之前，
 * 所以中文季数必须先解析成数值再比较。
 */
internal fun naturalCompare(a: String, b: String): Int {
    return NaturalSortKey(a).compareTo(NaturalSortKey(b))
}

/**
 * 目录路径比较：按 `/` 分段后逐段自然序，段数少者视为前缀（先）。
 *
 * 直接用 String.compareTo 会把 `第10季` 排在 `第2季` 前面（'1' < '2'），
 * 所以文件夹分组也必须走自然序，否则「季」写在目录名上的剧集会倒序。
 */
internal fun compareFolderPath(a: String, b: String): Int {
    return FolderSortKey(a).compareTo(FolderSortKey(b))
}

/** 自然排序预解析段：批量排序时每个名称只解析一次，避免 O(n log n) 次重复分词。 */
private class NaturalSortKey(val raw: String) {
    private data class Segment(
        val isNumber: Boolean,
        val raw: String,
        val canonicalNumber: String?,
    )

    private val segments: List<Segment> = buildList {
        var i = 0
        while (i < raw.length) {
            val isNumber = isNumberLead(raw[i])
            val end = if (isNumber) {
                numberRunEnd(raw, i)
            } else {
                var k = i
                while (k < raw.length && !isNumberLead(raw[k])) k++
                k
            }
            val part = raw.substring(i, end)
            add(Segment(isNumber, part, if (isNumber) canonicalNumberRun(part) else null))
            i = end
        }
    }

    fun compareTo(other: NaturalSortKey): Int {
        val common = minOf(segments.size, other.segments.size)
        for (index in 0 until common) {
            val left = segments[index]
            val right = other.segments[index]
            if (left.isNumber != right.isNumber) return if (left.isNumber) -1 else 1
            val cmp = if (left.isNumber) {
                if (left.canonicalNumber != null && right.canonicalNumber != null) {
                    compareDigitSegments(left.canonicalNumber, right.canonicalNumber)
                } else {
                    compareTextSegments(left.raw, right.raw)
                }
            } else {
                compareTextSegments(left.raw, right.raw)
            }
            if (cmp != 0) return cmp
        }
        if (raw.length != other.raw.length) return raw.length.compareTo(other.raw.length)
        return raw.compareTo(other.raw)
    }
}

/** 文件夹路径预解析：分段规则与 [compareFolderPath] 保持一致（含末尾 `/` 语义）。 */
private class FolderSortKey(val raw: String) {
    private val segments: List<NaturalSortKey> = buildList {
        var i = 0
        while (i < raw.length) {
            val end = raw.indexOf('/', i).let { if (it < 0) raw.length else it }
            add(NaturalSortKey(raw.substring(i, end)))
            if (end >= raw.length) break
            i = end + 1
        }
    }

    fun compareTo(other: FolderSortKey): Int {
        val common = minOf(segments.size, other.segments.size)
        for (index in 0 until common) {
            val cmp = segments[index].compareTo(other.segments[index])
            if (cmp != 0) return cmp
        }
        return when {
            segments.size == other.segments.size -> raw.compareTo(other.raw)
            segments.size < other.segments.size -> -1
            else -> 1
        }
    }
}

private class PlaylistSortKey(val item: MediaItemData) {
    val name = NaturalSortKey(item.name)
    val folder = item.folderKey.takeIf { it.isNotEmpty() }?.let(::FolderSortKey)
    val uri = item.uri.toString()
}

private fun List<MediaItemData>.sortedWithKeys(
    comparator: (PlaylistSortKey, PlaylistSortKey) -> Int,
): List<MediaItemData> {
    if (size < 2) return this
    return map(::PlaylistSortKey)
        .sortedWith { a, b -> comparator(a, b) }
        .map { it.item }
}

private fun compareSortKeysDefault(a: PlaylistSortKey, b: PlaylistSortKey): Int {
    val aFolder = a.folder
    val bFolder = b.folder
    if ((aFolder == null) != (bFolder == null)) return if (aFolder == null) 1 else -1
    if (aFolder != null && bFolder != null) {
        val byFolder = aFolder.compareTo(bFolder)
        if (byFolder != 0) return byFolder
    }
    val byName = a.name.compareTo(b.name)
    if (byName != 0) return byName
    return a.uri.compareTo(b.uri)
}

private fun compareSortKeysByName(a: PlaylistSortKey, b: PlaylistSortKey): Int {
    val byName = a.name.compareTo(b.name)
    return if (byName != 0) byName else a.uri.compareTo(b.uri)
}

private fun compareSortKeysByDuration(a: PlaylistSortKey, b: PlaylistSortKey): Int {
    val ad = if (a.item.duration > 0) a.item.duration else Long.MAX_VALUE
    val bd = if (b.item.duration > 0) b.item.duration else Long.MAX_VALUE
    val byDuration = ad.compareTo(bd)
    return if (byDuration != 0) byDuration else compareSortKeysByName(a, b)
}

/** 文件夹分组（未分组置后）→ 名称自然序 → URI 兜底。 */
internal fun comparePlaylistItems(a: MediaItemData, b: MediaItemData): Int {
    return compareSortKeysDefault(PlaylistSortKey(a), PlaylistSortKey(b))
}

internal fun sortPlaylist(items: List<MediaItemData>): List<MediaItemData> =
    items.sortedWithKeys(::compareSortKeysDefault)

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
private fun comparePlaylistByName(a: MediaItemData, b: MediaItemData): Int =
    compareSortKeysByName(PlaylistSortKey(a), PlaylistSortKey(b))

private fun sortPlaylistByName(items: List<MediaItemData>): List<MediaItemData> =
    items.sortedWithKeys(::compareSortKeysByName)

/** 按时长从短到长排列（跨文件夹）；时长未知的排最后，同时长按名称自然序。 */
private fun comparePlaylistByDuration(a: MediaItemData, b: MediaItemData): Int =
    compareSortKeysByDuration(PlaylistSortKey(a), PlaylistSortKey(b))

private fun sortPlaylistByDuration(items: List<MediaItemData>): List<MediaItemData> =
    items.sortedWithKeys(::compareSortKeysByDuration)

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
    val comparator: (MediaItemData, MediaItemData) -> Int = when (orderMode) {
        PlaylistOrderMode.DEFAULT -> ::comparePlaylistItems
        PlaylistOrderMode.NAME -> ::comparePlaylistByName
        PlaylistOrderMode.DURATION -> ::comparePlaylistByDuration
        PlaylistOrderMode.MANUAL -> return items + item
    }
    // 现有列表已经按 mode 有序，二分定位即可，避免每打开一个外部文件都全量排序。
    var low = 0
    var high = items.size
    while (low < high) {
        val mid = (low + high) ushr 1
        if (comparator(items[mid], item) <= 0) low = mid + 1 else high = mid
    }
    val result = ArrayList<MediaItemData>(items.size + 1)
    result.addAll(items.subList(0, low))
    result.add(item)
    result.addAll(items.subList(low, items.size))
    return result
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
    for ((val uri, val duration) in items) {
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

/** 播放列表增量落盘差异：只删除消失的 URI、只重写发生变化的实体。 */
internal data class PlaylistPersistDiff(
    val deletes: Set<String>,
    val upserts: List<PlaylistItemEntity>,
)

internal fun diffPlaylistEntities(
    persisted: List<PlaylistItemEntity>,
    desired: List<PlaylistItemEntity>,
): PlaylistPersistDiff {
    val persistedByUri = persisted.associateBy { it.uri }
    val desiredUris = desired.mapTo(HashSet(desired.size)) { it.uri }
    val deletes = LinkedHashSet<String>()
    for ((uri) in persisted) {
        if (uri !in desiredUris) deletes.add(uri)
    }
    val upserts = desired.filter { persistedByUri[it.uri] != it }
    return PlaylistPersistDiff(deletes, upserts)
}

package io.github.niu0506.player.domain

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.IntentCompat
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.model.mediaKey

/*
 * 播放列表与播放位置的判定规则。
 * ============================================================
 * 从 MainActivity 抽出的顶层纯函数与纯数据类：不依赖 Activity、不持有状态，
 * 全部由 JVM 单测直接覆盖。放在独立文件里，既降低 MainActivity 的体积，
 * 也让「这些规则可以被单独验证」这件事在文件结构上可见。
 *
 *   PendingDeletion / shouldCommitPendingDeletion   撤销窗口的身份校验
 *   DeleteStrategy / resolveDeleteStrategy          媒体文件删除的路径选择
 *   extractPlayableUri                              外部 Intent 解析
 *   isMediaStoreMediaUri                            媒体库归属判定
 *   shouldSeekOnRestore / shouldKeepLivePositionOnSelect / displayedProgressValue
 *                                                   断点续播与进度展示规则
 *   QueueItemSnapshot / QueueEdit / planQueueDiff   播放队列最小差分
 */

// 播放队列差分：只描述增/删/移/换，不依赖 Media3，便于单测。

/** 撤销窗口内暂存的删除；[index] 是删除时它在列表中的位置。 */
internal data class PendingDeletion(val item: MediaItemData, val index: Int)

/**
 * 一次提示的关闭回调能否结算 [current] 这笔待提交删除。
 *
 * 提示收起带退出动画，上一条提示的关闭回调会晚于下一笔删除入队才执行；回调必须携带
 * 产生它的那一笔，只有它仍是当前待提交项时才允许结算，否则会把新那笔提前结算掉，
 * 使它的「撤销」静默失效、并把它的播放进度提前清除。
 */
internal fun shouldCommitPendingDeletion(
    current: PendingDeletion?,
    dismissed: PendingDeletion,
): Boolean = current === dismissed

/**
 * 删除媒体文件所走的路径。
 *
 * 判定与执行分开：[resolveDeleteStrategy] 是纯逻辑，由 JVM 单测锁死版本边界；真正调用
 * Android API 的分支仍各自保留字面的 `Build.VERSION.SDK_INT >= X` 判断，因为 lint 的
 * NewApi 检查只认这种写法。
 */
internal enum class DeleteStrategy {
    /** Android 11+：通过系统删除确认弹窗删除。 */
    SYSTEM_DELETE_REQUEST,

    /** Android 10：直接删除，遇到可恢复的安全异常时复用系统确认。 */
    DIRECT_DELETE_WITH_CONSENT,

    /** Android 9 及以下且已有写权限：直接删除。 */
    DIRECT_DELETE_LEGACY,

    /** Android 9 及以下且没有写权限：先申请写权限。 */
    REQUEST_WRITE_PERMISSION,
}

/**
 * 选择删除媒体文件的路径。
 *
 * [sdkInt] 传 `Build.VERSION.SDK_INT`，[hasLegacyWritePermission] 传当前是否持有
 * `WRITE_EXTERNAL_STORAGE`。Android 10 起不关心该权限，因此它只在 Q 以下生效。
 */
internal fun resolveDeleteStrategy(
    sdkInt: Int,
    hasLegacyWritePermission: Boolean,
): DeleteStrategy = when {
    sdkInt >= Build.VERSION_CODES.R -> DeleteStrategy.SYSTEM_DELETE_REQUEST
    sdkInt >= Build.VERSION_CODES.Q -> DeleteStrategy.DIRECT_DELETE_WITH_CONSENT
    hasLegacyWritePermission -> DeleteStrategy.DIRECT_DELETE_LEGACY
    else -> DeleteStrategy.REQUEST_WRITE_PERMISSION
}

/** 从 ACTION_VIEW / ACTION_SEND 意图中取出待播放的媒体 URI。 */
internal fun extractPlayableUri(intent: Intent?): Uri? = when (intent?.action) {
    Intent.ACTION_VIEW -> intent.data
    Intent.ACTION_SEND -> intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
        ?: IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)
    else -> null
}

/** 是否媒体库文件（可通过系统删除请求删除）；外部来源的文件只能从播放列表移除。 */
internal fun isMediaStoreMediaUri(uri: String): Boolean =
    uri.startsWith("content://${MediaStore.AUTHORITY}/", ignoreCase = true)

/**
 * 拖拽结束后提交给仓库的锚点下标。
 *
 * [from] 是拖拽开始时的下标，[to] 是松手时被拖条目的最终下标。向下移动时，
 * 最终位置上方那条（`to - 1`）在原列表中仍处在 `to` 的位置；向上移动时，
 * 最终位置下方那条（`to + 1`）仍在 `to` 的位置。仓库按该锚点的下标移动
 * [from] 项即可复现界面顺序。不能取「最后一次交换的对象」：拖拽过程中来回
 * 越过同一项时，最后交换的项并不是最终落位所需的相邻项。
 */
internal fun queueDragAnchorIndex(from: Int, to: Int): Int? = when {
    from < 0 || to < 0 -> null
    from == to -> null
    to > from -> to - 1
    else -> to + 1
}

/**
 * 恢复上次播放时是否真的需要 seek。
 *
 * 不是当前项时必须 seek，才能选中上次播放的条目（冷启动时队列停在第一项）。已经是当前项
 * 时以服务侧的实时位置为准：只有它停在开头（队列刚重建）才按断点续播；位置已经往前走了，
 * 说明这就是后台播放到的位置，再 seek 只会把进度退回旧值，还会被服务判定为
 * 「用户显式回到开头」而删掉该条目的播放记忆（含「已看完」标记）。
 */
internal fun shouldSeekOnRestore(
    hasResumePosition: Boolean,
    isCurrentItem: Boolean,
    livePositionMs: Long,
): Boolean = !isCurrentItem || (livePositionMs <= 0L && hasResumePosition)

/**
 * 用户点选条目时是否保持播放器现状。
 *
 * 点的就是当前这条、而且它没播完、位置也已经往前走时，播放器位置才是权威的：此时按落盘
 * 断点续播只会把后台播到的进度退回旧位置。已播完（用户想重播）或位置停在开头时才动位置。
 */
internal fun shouldKeepLivePositionOnSelect(
    isCurrentItem: Boolean,
    ended: Boolean,
    livePositionMs: Long,
): Boolean = isCurrentItem && !ended && livePositionMs > 0L

/**
 * 列表里显示的进度值。
 *
 * 正在播放的条目以播放器实时位置为准（落盘是定时的，只读记录会显示旧进度）。但播放器
 * 已经到末尾时要用已落盘的完成标记：列表（扫描）时长与播放器时长口径可能不一致，用实时
 * 位置会把「已看完」显示成未播完，还会看起来留着续播点。
 */
internal fun displayedProgressValue(
    storedProgressMs: Long,
    livePositionMs: Long,
    playerDurationMs: Long,
): Long = PlaybackProgressPolicy.displayPosition(
    storedProgressMs = storedProgressMs,
    livePositionMs = livePositionMs,
    playerDurationMs = playerDurationMs,
)

internal data class QueueItemSnapshot(val uri: String, val title: String?)

/** 队列差异操作；索引均为执行该操作时的实时下标。 */
internal sealed interface QueueEdit {
    data class Add(val index: Int) : QueueEdit

    data class Remove(val index: Int) : QueueEdit

    data class Move(val fromIndex: Int, val toIndex: Int) : QueueEdit

    data class Replace(val index: Int) : QueueEdit
}

/** [requiresFullReset] 为 true 时应整体重建。 */
internal data class QueueDiffPlan(
    val edits: List<QueueEdit>,
    val requiresFullReset: Boolean,
)

/**
 * 返回从 [start] 开始、插入下标真正连续的一段 [QueueEdit.Add] 的结束位置（不含）。
 *
 * [QueueEdit.Add] 的下标是"执行到这一步时的队列下标"，不是目标列表下标。两次插入之间
 * 如果隔着已经匹配的条目，它们的下标并不连续，不能合并成一次 `addMediaItems(start, items)`：
 * 例如 `[1, 3] -> [0, 1, 2, 3]` 会生成 `Add(0), Add(2)`，合并插入 `[0, 2]` 会得到
 * `[0, 2, 1, 3]`。只有 `add.index == 起始下标 + 已收集条数` 时才能安全合并。
 */
internal fun contiguousAddEnd(edits: List<QueueEdit>, start: Int): Int {
    val first = edits.getOrNull(start) as? QueueEdit.Add ?: return start
    var end = start
    var expectedIndex = first.index
    while (end < edits.size) {
        val add = edits[end] as? QueueEdit.Add ?: break
        if (add.index != expectedIndex) break
        expectedIndex++
        end++
    }
    return end
}

/**
 * 当前项被移除、队列必须整体重建时的起始下标。
 *
 * 不能直接把旧下标截到新列表长度：批量删除可能同时删掉了当前项前面的条目。这里从
 * 旧队列中当前项之后找第一个仍存在于目标列表的条目，找不到再向前找，保持与单条删除
 * 一致的“顺延到下一首”语义。
 */
internal fun fallbackQueueStartIndex(
    oldQueueUris: List<String>,
    currentIndex: Int,
    targetUris: List<String>,
): Int {
    if (targetUris.isEmpty() || currentIndex !in oldQueueUris.indices) return 0
    val targetKeys = targetUris.map { mediaKey(it).value }
    for (index in currentIndex + 1 until oldQueueUris.size) {
        val targetIndex = targetKeys.indexOf(mediaKey(oldQueueUris[index]).value)
        if (targetIndex >= 0) return targetIndex
    }
    for (index in currentIndex - 1 downTo 0) {
        val targetIndex = targetKeys.indexOf(mediaKey(oldQueueUris[index]).value)
        if (targetIndex >= 0) return targetIndex
    }
    return 0
}

/**
 * 计算把 [current] 变成 [target] 的最小操作序列，按执行顺序返回。
 * 依次处理：删除多余项 → 前移/插入目标项 → 截断尾部 → 替换标题。
 */
internal fun planQueueDiff(
    current: List<QueueItemSnapshot>,
    target: List<QueueItemSnapshot>,
    currentUri: String?,
): QueueDiffPlan {
    val targetKeys = target.map { mediaKey(it.uri).value }
    // 当前项被移除时无法保住播放位置，整体重建
    if (currentUri != null && mediaKey(currentUri).value !in targetKeys) {
        return QueueDiffPlan(emptyList(), requiresFullReset = true)
    }

    val working = current.toMutableList()
    val edits = mutableListOf<QueueEdit>()
    val targetKeySet = targetKeys.toSet()

    // 从后往前删除目标中不存在的项，避免下标漂移
    for (index in working.indices.reversed()) {
        if (mediaKey(working[index].uri).value !in targetKeySet) {
            working.removeAt(index)
            edits += QueueEdit.Remove(index)
        }
    }

    // 逐位对齐：能移动就移动，不能移动就插入
    for (index in target.indices) {
        if (index < working.size &&
            mediaKey(working[index].uri).value == targetKeys[index]
        ) continue

        val found = (index + 1 until working.size)
            .firstOrNull { mediaKey(working[it].uri).value == targetKeys[index] }
        if (found != null) {
            val moved = working.removeAt(found)
            working.add(index, moved)
            edits += QueueEdit.Move(found, index)
        } else {
            working.add(index, target[index])
            edits += QueueEdit.Add(index)
        }
    }

    while (working.size > target.size) {
        val index = working.lastIndex
        working.removeAt(index)
        edits += QueueEdit.Remove(index)
    }

    if (working.map { mediaKey(it.uri).value } != targetKeys) {
        // 出现重复 URI 等异常时整体重建
        return QueueDiffPlan(emptyList(), requiresFullReset = true)
    }

    // 结构一致后只替换标题变化的条目，避免重建媒体源
    for (index in target.indices) {
        if (working[index].title != target[index].title) {
            working[index] = target[index]
            edits += QueueEdit.Replace(index)
        }
    }

    return QueueDiffPlan(edits, requiresFullReset = false)
}

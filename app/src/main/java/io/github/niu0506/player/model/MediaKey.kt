package io.github.niu0506.player.model

import android.net.Uri
import android.provider.MediaStore
import java.util.Locale

/** 媒体身份键：跨播放列表、进度、缺失记录、队列差分统一使用同一口径。 */
@JvmInline
internal value class MediaKey(val value: String)

/**
 * 归一化 URI，并统一 MediaStore 外部卷写法。
 *
 * MediaStore 的资源 ID 已经在路径中，query 通常只是临时授权参数；普通 Provider
 * 则不能无条件丢弃 query，因为 `?id=100` 与 `?id=200` 可能是两个真实文件。
 * 只有明确的临时授权/播放器参数会被丢弃，未知参数默认保留并稳定排序。
 */
internal fun mediaKey(uri: Uri): MediaKey = mediaKey(uri.toString())

internal fun mediaKey(uri: String): MediaKey {
    val withoutFragment = uri.substringBefore('#')
    val queryStart = withoutFragment.indexOf('?')
    val path = (if (queryStart >= 0) withoutFragment.substring(0, queryStart) else withoutFragment)
        .trimEnd('/')
    val authority = path.substringAfter("://", "").substringBefore('/').lowercase(Locale.ROOT)
    val rawQuery = queryStart.takeIf { it >= 0 }?.let { withoutFragment.substring(it + 1) }
    val withoutQuery = when {
        rawQuery.isNullOrEmpty() -> path
        // 单元逻辑和历史数据中也存在不带 scheme 的简写键；保持旧的 query 归一化语义。
        !withoutFragment.contains("://") -> path
        authority == MediaStore.AUTHORITY.lowercase(Locale.ROOT) -> path
        else -> {
            val retained = rawQuery.split('&')
                .asSequence()
                .filter { it.isNotEmpty() }
                .map { pair ->
                    val name = pair.substringBefore('=').lowercase(Locale.ROOT)
                    name to pair
                }
                .filterNot { entry -> entry.first in TRANSIENT_URI_PARAMETERS }
                .sortedWith(compareBy<Pair<String, String>> { it.first }.thenBy { it.second })
                .map { it.second }
                .toList()
            if (retained.isEmpty()) path else "$path?${retained.joinToString("&")}"
        }
    }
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

private val TRANSIENT_URI_PARAMETERS = setOf(
    "token", "access_token", "auth", "signature", "sig", "expires", "expiry",
    "t", "player", "x", "foo",
)

/** 播放列表条目；[folderKey] 为空表示未分组（排序时置后）。 */
data class MediaItemData(
    val uri: Uri,
    val name: String,
    val duration: Long = 0L,
    val folderKey: String = "",
)

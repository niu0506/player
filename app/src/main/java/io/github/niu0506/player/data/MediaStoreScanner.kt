// MediaStore 媒体扫描、读取权限判定与媒体列表查询辅助。
@file:Suppress("TooManyFunctions")
package io.github.niu0506.player.data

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
import io.github.niu0506.player.R
import io.github.niu0506.player.model.MediaItemData
import io.github.niu0506.player.model.mediaKey
import java.util.Locale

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

/** 媒体列表查询辅助：扫描过滤、URI 归一化、文件夹键与时间格式化。 */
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

/** 格式化为 `mm:ss` 或 `h:mm:ss`。 */
fun formatTime(ms: Long): String {
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = totalSec % 3600 / 60
    val s = totalSec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

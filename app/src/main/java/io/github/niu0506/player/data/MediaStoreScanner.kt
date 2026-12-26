package io.github.niu0506.player.data

import android.content.Context
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.BaseColumns
import android.provider.MediaStore
import android.util.Log
import io.github.niu0506.player.R
import io.github.niu0506.player.model.MediaItemData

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

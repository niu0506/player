@file:Suppress("TooManyFunctions")
package io.github.niu0506.player

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.os.StatFs
import android.provider.BaseColumns
import android.provider.MediaStore
import android.util.Log
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Locale

// MediaStore 媒体扫描、读取权限判定与媒体列表查询辅助。

/** MediaStore 扫描器：用 RELATIVE_PATH 分组。 */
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
            MediaStore.MediaColumns.RELATIVE_PATH,
        ) + extraColumns
        return try {
            val cursor = context.contentResolver.query(
                contentUri, projection, null, null, null
            ) ?: return null
            cursor.use {
                val idIdx = it.getColumnIndexOrThrow(BaseColumns._ID)
                val nameIdx = it.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val durIdx = it.getColumnIndexOrThrow(MediaStore.MediaColumns.DURATION)
                val folderIdx = it.getColumnIndex(MediaStore.MediaColumns.RELATIVE_PATH)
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
        val raw = cursor.getString(folderIdx) ?: return ""
        return folderKeyFromRelativePath(raw)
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

/** 排除铃声、通知音、闹钟音、非音乐与录音；系统无该列时 [isRecording] 传 0。 */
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

/** 格式化为 `mm:ss` 或 `h:mm:ss`。 */
fun formatTime(ms: Long): String {
    val totalSec = ms / 1000
    val h = totalSec / 3600
    val m = totalSec % 3600 / 60
    val s = totalSec % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%02d:%02d", m, s)
}

// 外部打开文件的权限与持久化策略。

/**
 * 媒体库 URI 在已有对应读取权限时可以直接长期引用，无需复制。
 *
 * `content://media/external/...` 与 `content://media/external_primary/...` 都指向
 * MediaStore，实际能力取决于视频/音频分区权限。
 */
internal fun canUseOriginalMediaUri(
    uri: String,
    hasVideoAccess: Boolean,
    hasAudioAccess: Boolean,
): Boolean {
    if (!isMediaStoreMediaUri(uri)) return false
    val path = uri.substringBefore('?')
    return when {
        path.contains("/video/", ignoreCase = true) -> hasVideoAccess
        path.contains("/audio/", ignoreCase = true) -> hasAudioAccess
        else -> hasVideoAccess || hasAudioAccess
    }
}

/**
 * 外部来源（ACTION_VIEW / ACTION_SEND）的文件通常只有临时读权限。
 *
 * 不能直接把临时 content URI 写进播放列表：进程重启后授权消失，条目会变成打不开的死数据。
 * 优先申请可持久化读权限；来源不支持时复制到应用私有目录，保证重启后仍可播放。
 */
internal object ExternalMediaStore {

    private const val TAG = "ExternalMediaStore"
    private const val DIR_NAME = "external_media"
    private const val MIN_REMAINING_BYTES = 16L * 1024L * 1024L
    private const val COPY_BUFFER_BYTES = 128 * 1024

    /** 复制是磁盘级临界区：避免两个导入同时写同一个副本或耗尽剩余空间。 */
    private val copyMutex = Mutex()

    /** 只有来源明确授予 persistable 标记时，takePersistableUriPermission 才可能成功。 */
    fun canPersist(intentFlags: Int): Boolean =
        intentFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0

    /** 尝试把临时读授权升级为跨进程持久读授权。 */
    fun takePersistableReadPermission(context: Context, uri: Uri, intentFlags: Int): Boolean {
        return canPersist(intentFlags) && runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }.isSuccess
    }

    /** 媒体库文件且已有读取权限：直接使用原 URI，避免复制出重复条目。 */
    fun canPlayDirectly(context: Context, uri: Uri): Boolean = canUseOriginalMediaUri(
        uri = uri.toString(),
        // 只认完整分区读取权限：Android 14 的「选中项」授权不保证该 URI
        // 在进程重启后仍然可读，不能作为长期引用依据。
        hasVideoAccess = hasVideoReadAccess(context, includePartial = false),
        hasAudioAccess = hasAudioReadAccess(context, includePartial = false),
    )

    /**
     * 把来源 URI 复制到应用私有目录，返回可长期播放的 file URI。
     * 复制是兜底路径：只在无法获得持久读权限时使用。
     */
    suspend fun copyToAppStorage(context: Context, uri: Uri, displayName: String): Uri? =
        copyMutex.withLock {
            val dir = File(context.filesDir, DIR_NAME)
            if (!dir.exists() && !dir.mkdirs()) return@withLock null

            val extensionSource = displayName.takeIf { it.substringAfterLast('.', "").isNotBlank() }
                ?: uri.lastPathSegment.orEmpty()
            val extension = safeExtension(extensionSource)
            val target = File(dir, "external_${digest(mediaKey(uri).value)}$extension")
            val marker = File(target.path + ".complete")
            // 只复用带完整长度标记的副本，避免把中断复制留下的非空文件当成成品。
            if (target.isFile && target.length() > 0L && marker.isFile) {
                val markedLength = runCatching {
                    marker.readText(Charsets.US_ASCII).trim().toLongOrNull()
                }.getOrNull()
                if (markedLength == target.length()) return@withLock Uri.fromFile(target)
            }
            // 旧标记只用于完整性检查，重新复制前先作废，避免失败后误复用旧长度。
            marker.delete()

            val expectedLength = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
            }.getOrNull()?.takeIf { it > 0L }
            if (!hasEnoughSpace(dir, expectedLength ?: 0L)) {
                Log.w(TAG, "复制外部媒体前剩余空间不足: $uri")
                return@withLock null
            }

            val temp = File(dir, "external_${digest(uri.toString())}.${System.nanoTime()}.part")
            var replacement: File? = null
            var published = false
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw IOException("无法打开外部媒体输入流")
                var copied = 0L
                input.use { source ->
                    temp.outputStream().buffered(COPY_BUFFER_BYTES).use { sink ->
                        val buffer = ByteArray(COPY_BUFFER_BYTES)
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = source.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            val remaining = expectedLength?.let { (it - copied).coerceAtLeast(0L) }
                                ?: COPY_BUFFER_BYTES.toLong()
                            if (!hasEnoughSpace(dir, remaining)) {
                                throw IOException("外部媒体复制空间不足")
                            }
                            sink.write(buffer, 0, read)
                            copied += read
                        }
                    }
                }
                currentCoroutineContext().ensureActive()
                if (copied <= 0L || (expectedLength != null && copied != expectedLength)) {
                    throw IOException("外部媒体复制结果大小异常: $copied / $expectedLength")
                }
                if (!temp.renameTo(target)) {
                    // 同目录 rename 通常是原子的；极少数 Provider/文件系统不支持时，
                    // 先复制到另一临时文件，再一次性改名，绝不直接覆盖 target。
                    replacement = File(dir, "${target.name}.${System.nanoTime()}.replace")
                    temp.copyTo(replacement, overwrite = false)
                    temp.delete()
                    if (target.exists() && !target.delete()) {
                        replacement.delete()
                        throw IOException("无法替换外部媒体副本")
                    }
                    if (!replacement.renameTo(target)) {
                        replacement.delete()
                        throw IOException("无法发布外部媒体副本")
                    }
                }
                // 标记只用于下次快速复用；写入失败不影响已发布的完整副本。
                try {
                    marker.writeText("$copied\n", Charsets.US_ASCII)
                } catch (_: Exception) {
                    // 标记写入失败不影响已发布的完整副本。
                }
                published = true
                Uri.fromFile(target)
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "复制外部媒体失败: $uri", e)
                null
            } finally {
                temp.delete()
                if (!published) replacement?.delete()
            }
        }

    /** 删除单个副本；非本应用副本返回 false。 */
    fun deleteManagedCopy(context: Context, uri: Uri): Boolean {
        val file = managedCopyFile(context, uri) ?: return false
        val deleted = !file.exists() || file.delete()
        if (deleted) File(file.path + ".complete").delete()
        return deleted
    }

    /** 播放列表已不再引用该副本时删除它。 */
    fun deleteManagedCopyIfUnreferenced(
        context: Context,
        uri: Uri,
        referencedUris: Collection<String>,
    ) {
        val key = mediaKey(uri)
        if (referencedUris.any { mediaKey(it) == key }) return
        deleteManagedCopy(context, uri)
    }

    /** 重置本地数据时清空全部外部副本。 */
    fun deleteAllCopies(context: Context): Boolean {
        val dir = File(context.filesDir, DIR_NAME)
        return !dir.exists() || runCatching { dir.deleteRecursively() }.getOrDefault(false)
    }

    /**
     * 释放 [removedUris] 中已不再被播放列表引用的持久读授权。
     *
     * 持久授权由系统按 App 限额保存；条目移除后不归还，长期会耗尽配额，
     * 使后续外部文件只能退回复制。只释放本应用确实持有的授权。
     */
    fun releaseUnreferencedPersistedPermissions(
        context: Context,
        removedUris: Collection<String>,
        referencedUris: Collection<String>,
    ) {
        if (removedUris.isEmpty()) return
        val removedKeys = removedUris.mapTo(HashSet()) { mediaKey(it).value }
        val referencedKeys = referencedUris.mapTo(HashSet()) { mediaKey(it).value }
        releasePersistedReadPermissions(context) { key -> key in removedKeys && key !in referencedKeys }
    }

    /** 清空本地数据时归还全部持久读授权。 */
    fun releaseAllPersistedReadPermissions(context: Context) {
        releasePersistedReadPermissions(context) { true }
    }

    private fun releasePersistedReadPermissions(
        context: Context,
        shouldRelease: (String) -> Boolean,
    ) {
        val resolver = context.contentResolver
        val held = runCatching { resolver.persistedUriPermissions }.getOrNull() ?: return
        for (permission in held) {
            if (!permission.isReadPermission) continue
            if (!shouldRelease(mediaKey(permission.uri).value)) continue
            try {
                resolver.releasePersistableUriPermission(
                    permission.uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (_: Exception) {
                // 单个授权释放失败不阻断其余清理。
            }
        }
    }

    private fun managedCopyFile(context: Context, uri: Uri): File? {
        if (!uri.scheme.equals("file", ignoreCase = true)) return null
        val path = uri.path ?: return null
        val file = File(path).absoluteFile
        val dir = File(context.filesDir, DIR_NAME).absoluteFile
        return file.takeIf { it.parentFile == dir }
    }

    private fun safeExtension(name: String): String {
        val ext = name.substringAfterLast('.', "")
            .lowercase()
            .filter { it in 'a'..'z' || it in '0'..'9' }
        return if (ext.isNotEmpty() && ext.length <= 10) ".$ext" else ""
    }

    private fun hasEnoughSpace(dir: File, bytesNeeded: Long): Boolean {
        val stat = runCatching { StatFs(dir.absolutePath) }.getOrNull() ?: return false
        val reserve = MIN_REMAINING_BYTES
        val required = if (bytesNeeded > Long.MAX_VALUE - reserve) Long.MAX_VALUE
        else bytesNeeded + reserve
        return stat.availableBytes >= required
    }

    private fun digest(value: String): String {
        val bytes = MessageDigest.getInstance("SHA-256").digest(value.toByteArray(Charsets.UTF_8))
        return buildString(bytes.size * 2) {
            for (byte in bytes) {
                append(Character.forDigit((byte.toInt() ushr 4) and 0xf, 16))
                append(Character.forDigit(byte.toInt() and 0xf, 16))
            }
        }.take(24)
    }
}

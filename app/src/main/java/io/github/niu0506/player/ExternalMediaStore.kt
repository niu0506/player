/** 外部打开文件的权限与持久化策略。 */
package io.github.niu0506.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import java.io.File
import java.security.MessageDigest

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
    private const val ORPHAN_MIN_AGE_MS = 24 * 60 * 60 * 1000L

    /** 只有来源明确授予 persistable 标记时，takePersistableUriPermission 才可能成功。 */
    fun canPersist(intentFlags: Int): Boolean =
        intentFlags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION != 0

    /** 尝试把临时读授权升级为跨进程持久读授权。 */
    fun takePersistableReadPermission(context: Context, uri: Uri, intentFlags: Int): Boolean {
        if (!canPersist(intentFlags)) return false
        return runCatching {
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
    fun copyToAppStorage(context: Context, uri: Uri, displayName: String): Uri? {
        val dir = File(context.filesDir, DIR_NAME)
        if (!dir.exists() && !dir.mkdirs()) return null

        val extensionSource = displayName.takeIf { it.substringAfterLast('.', "").isNotBlank() }
            ?: uri.lastPathSegment.orEmpty()
        val extension = safeExtension(extensionSource)
        val target = File(dir, "external_${digest(mediaKey(uri).value)}$extension")
        if (target.exists() && target.length() > 0L) return Uri.fromFile(target)

        val temp = File(dir, "external_${digest(uri.toString())}.part")
        return try {
            val input = context.contentResolver.openInputStream(uri) ?: return null
            input.use { source ->
                temp.outputStream().use { sink -> source.copyTo(sink) }
            }
            if (temp.length() <= 0L) {
                temp.delete()
                return null
            }
            if (target.exists()) target.delete()
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
            Uri.fromFile(target)
        } catch (e: Exception) {
            Log.w(TAG, "复制外部媒体失败: $uri", e)
            temp.delete()
            null
        }
    }

    /** 删除单个副本；非本应用副本返回 false。 */
    fun deleteManagedCopy(context: Context, uri: Uri): Boolean {
        val file = managedCopyFile(context, uri) ?: return false
        return !file.exists() || file.delete()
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
            runCatching {
                resolver.releasePersistableUriPermission(
                    permission.uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
        }
    }

    /**
     * 清理不再被播放列表引用的副本（含中断复制留下的 .part 文件）。
     * 旧版本从不删除副本，启动时补做一次对账可回收历史占用。
     */
    fun pruneOrphans(context: Context, referencedUris: Collection<String>) {
        val dir = File(context.filesDir, DIR_NAME)
        val files = dir.listFiles() ?: return
        val cutoff = System.currentTimeMillis() - ORPHAN_MIN_AGE_MS
        val referencedPaths = HashSet<String>()
        for (raw in referencedUris) {
            if (!raw.startsWith("file:", ignoreCase = true)) continue
            val path = runCatching { raw.toUri().path }.getOrNull() ?: continue
            referencedPaths.add(File(path).absolutePath)
        }
        for (file in files) {
            if (!file.isFile) continue
            // 只回收一天以前的孤儿文件，避免与刚完成/正在进行的导入竞态。
            if (file.lastModified() < cutoff && file.absolutePath !in referencedPaths) {
                runCatching { file.delete() }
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

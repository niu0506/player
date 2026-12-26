// 外部打开文件的权限与持久化策略。
package io.github.niu0506.player.data

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.StatFs
import android.util.Log
import androidx.core.net.toUri
import io.github.niu0506.player.domain.isMediaStoreMediaUri
import io.github.niu0506.player.model.mediaKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File
import java.io.IOException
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
            val managedTarget = if (file.name.endsWith(".complete")) {
                File(file.path.removeSuffix(".complete"))
            } else {
                file
            }
            // 只回收一天以前的孤儿文件，避免与刚完成/正在进行的导入竞态。
            if (file.lastModified() < cutoff && managedTarget.absolutePath !in referencedPaths) {
                try {
                    file.delete()
                } catch (_: Exception) {
                    // 单个孤儿文件删除失败不影响后续清理。
                }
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

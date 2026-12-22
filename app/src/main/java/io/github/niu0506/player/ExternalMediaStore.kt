/** 外部打开文件的权限与持久化策略。 */
package io.github.niu0506.player

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import java.io.File
import java.security.MessageDigest

/**
 * 外部来源（ACTION_VIEW / ACTION_SEND）的文件通常只有临时读权限。
 *
 * 不能直接把临时 content URI 写进播放列表：进程重启后授权消失，条目会变成打不开的死数据。
 * 优先申请可持久化读权限；来源不支持时复制到应用私有目录，保证重启后仍可播放。
 */
internal object ExternalMediaStore {

    private const val TAG = "ExternalMediaStore"
    private const val DIR_NAME = "external_media"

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
        val target = File(dir, "external_${digest(uri.toString())}$extension")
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

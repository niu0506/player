// 更新模块的非界面状态：下载登记、APK 校验与清理，不依赖 Activity。
package io.github.niu0506.player.update

import android.app.DownloadManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.edit
import androidx.core.net.toUri
import io.github.niu0506.player.R
import java.io.File
import java.security.MessageDigest

internal data class PendingDownload(
    val id: Long,
    val version: String,
    val sha256: String?,
)

internal data class ApkValidationResult(
    val validation: ApkValidation,
    val file: File? = null,
)

/**
 * 更新下载/校验的数据入口。
 *
 * 只依赖应用 Context，因此可在 Activity 不可见时推进；对话框、权限引导和系统安装 Intent
 * 仍由 UpdateManager 负责。
 */
internal class UpdateStore(context: Context) {

    private val appContext = context.applicationContext

    private val downloadManager: DownloadManager by lazy {
        appContext.getSystemService(Context.DOWNLOAD_SERVICE) as DownloadManager
    }

    private val downloadPrefs by lazy {
        appContext.getSharedPreferences(DOWNLOAD_PREFS, Context.MODE_PRIVATE)
    }

    private fun updateDir(): File? = appContext.getExternalFilesDir(VERIFIED_APK_DIR)

    private fun apkFileName(version: String): String =
        "$APK_NAME_PREFIX${version.replace(APK_NAME_UNSAFE_CHARS, "_")}$APK_NAME_SUFFIX"

    private fun verifiedApkTarget(version: String): File? =
        updateDir()?.let { File(it, apkFileName(version)) }

    fun cleanupUpdateApks() {
        updateDir()?.listFiles()?.forEach { it.delete() }
    }

    fun readPendingDownload(): PendingDownload? {
        val id = downloadPrefs.getLong(KEY_DOWNLOAD_ID, -1L)
        if (id < 0) return null
        return PendingDownload(
            id = id,
            version = downloadPrefs.getString(KEY_DOWNLOAD_VERSION, "").orEmpty(),
            sha256 = parseSha256Digest(downloadPrefs.getString(KEY_DOWNLOAD_SHA256, null)),
        )
    }

    private fun persistDownload(pending: PendingDownload) {
        downloadPrefs.edit {
            putLong(KEY_DOWNLOAD_ID, pending.id)
                .putString(KEY_DOWNLOAD_VERSION, pending.version)
                .putString(KEY_DOWNLOAD_SHA256, pending.sha256.orEmpty())
        }
    }

    fun clearPersistedDownload() {
        downloadPrefs.edit {
            remove(KEY_DOWNLOAD_ID).remove(KEY_DOWNLOAD_VERSION)
                .remove(KEY_DOWNLOAD_SHA256)
                // 抑制标记不能比它所属的那次下载活得更久
                .remove(KEY_INSTALL_DECLINED)
        }
    }

    fun isInstallDeclined(): Boolean =
        downloadPrefs.getBoolean(KEY_INSTALL_DECLINED, false)

    fun setInstallDeclined(declined: Boolean) {
        downloadPrefs.edit {
            if (declined) putBoolean(KEY_INSTALL_DECLINED, true)
            else remove(KEY_INSTALL_DECLINED)
        }
    }

    /**
     * 查询下载状态；查询本身失败返回 null，由调用方按「未知」保守处理。
     *
     * 不能把查询异常映射成 STATUS_FAILED：那会被当成下载失败而清掉登记、重复入队。
     */
    fun queryDownloadStatus(id: Long): Int? {
        return try {
            val cursor = downloadManager.query(DownloadManager.Query().setFilterById(id))
                ?: return null
            cursor.use {
                if (it.moveToFirst()) {
                    it.getInt(it.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                } else {
                    DownloadManager.STATUS_FAILED
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "查询下载状态失败: $id", e)
            null
        }
    }

    fun hasActiveDownload(): Boolean {
        val pending = readPendingDownload() ?: return false
        val status = queryDownloadStatus(pending.id) ?: return true
        return status != DownloadManager.STATUS_FAILED
    }

    /**
     * 入队下载到应用专属外部目录，下载产物即最终校验位置，不再复制第二份。
     * DownloadManager 只接受 file://，这里用 setDestinationInExternalFilesDir 满足该限制。
     */
    fun enqueueDownload(url: String, version: String, sha256: String?) {
        val fileName = apkFileName(version)
        // 丢弃上次校验的副本，避免指向旧版本
        cleanupUpdateApks()
        val request = DownloadManager.Request(url.toUri())
            .setTitle(appContext.getString(R.string.update_download_title, version))
            .setDescription(appContext.getString(R.string.update_download_description))
            .setMimeType(APK_MIME)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setDestinationInExternalFilesDir(appContext, VERIFIED_APK_DIR, fileName)
        val id = downloadManager.enqueue(request)
        persistDownload(PendingDownload(id, version, sha256))
    }

    fun installedVersionName(): String? = try {
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.packageManager.getPackageInfo(
                appContext.packageName,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        }
        info.versionName?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }

    /** 校验下载产物（包名 / 版本 / SHA-256）；失败路径删除残留文件，通过才返回文件。 */
    fun validateDownloadedApk(pending: PendingDownload): ApkValidationResult {
        val target = verifiedApkTarget(pending.version)
            ?: return ApkValidationResult(ApkValidation.INVALID)
        var verified = false
        return try {
            if (!target.exists() || target.length() == 0L) {
                ApkValidationResult(ApkValidation.INVALID)
            } else {
                val digest = MessageDigest.getInstance("SHA-256")
                target.inputStream().use { input ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        digest.update(buffer, 0, read)
                    }
                }
                @Suppress("DEPRECATION")
                val info = appContext.packageManager.getPackageArchiveInfo(target.absolutePath, 0)
                    ?: return ApkValidationResult(ApkValidation.INVALID)
                if (info.packageName != appContext.packageName) {
                    return ApkValidationResult(ApkValidation.INVALID)
                }
                val actualVersion = info.versionName
                if (actualVersion.isNullOrBlank() || actualVersion != pending.version) {
                    return ApkValidationResult(ApkValidation.INVALID)
                }
                val actualHash = toHex(digest.digest())
                val checksum = verifyApkChecksum(pending.sha256, actualHash)
                if (checksum != ApkValidation.OK) {
                    if (checksum == ApkValidation.MISSING_CHECKSUM) {
                        Log.w(TAG, "更新包未提供 SHA-256，无法验证完整性，判定下载失败")
                    } else {
                        Log.w(TAG, "更新包校验和不匹配：期望 ${pending.sha256}，实际 $actualHash")
                    }
                    ApkValidationResult(checksum)
                } else {
                    verified = true
                    ApkValidationResult(ApkValidation.OK, target)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "读取下载产物失败", e)
            ApkValidationResult(ApkValidation.INVALID)
        } finally {
            // 校验通过才保留 target；失败路径删掉残留文件
            if (!verified) target.delete()
        }
    }

    private companion object {
        const val TAG = "UpdateStore"
        const val DOWNLOAD_PREFS = "update_download"
        const val KEY_DOWNLOAD_ID = "downloadId"
        const val KEY_DOWNLOAD_VERSION = "downloadVersion"
        const val KEY_DOWNLOAD_SHA256 = "downloadSha256"
        const val KEY_INSTALL_DECLINED = "installDeclined"
        const val APK_NAME_PREFIX = "player-v"
        const val APK_NAME_SUFFIX = "-release.apk"
        const val VERIFIED_APK_DIR = "updates"
        val APK_NAME_UNSAFE_CHARS = Regex("[^A-Za-z0-9._-]")
    }
}

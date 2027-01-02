package io.github.niu0506.player.ui

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.provider.Settings
import android.util.Log
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withResumed
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import io.github.niu0506.player.APK_MIME
import io.github.niu0506.player.ApkValidation
import io.github.niu0506.player.R
import io.github.niu0506.player.UpdateChecker
import io.github.niu0506.player.UpdateStore
import io.github.niu0506.player.isDownloadedVersionInstalled
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 应用内更新管理器：检查、下载、校验并调起系统安装器。
 *
 * @param onUpToDate 手动检查且已是最新版本时的内联反馈（更新入口本身）
 */
class UpdateManager(
    private val activity: AppCompatActivity,
    private val onUpToDate: () -> Unit,
) {

    companion object {
        private const val TAG = "UpdateManager"

        /** 与 AndroidManifest 中 FileProvider 的 authorities 保持一致。 */
        private const val FILE_PROVIDER_SUFFIX = ".fileprovider"
    }

    private val store by lazy { UpdateStore(activity) }

    private var verifiedApkFile: File? = null

    private var downloadBusy = false

    /** 校验下载产物进行中；与发起下载的忙碌状态分开，避免极速完成时被丢弃。 */
    private var validatingDownload = false

    private var installPermissionDialog: AlertDialog? = null

    private var shownUpdateDialog: AlertDialog? = null

    private val downloadCompleteReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
            val id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
            activity.lifecycleScope.launch {
                val pending = store.readPendingDownload() ?: return@launch
                if (id != pending.id) return@launch
                handleDownloadOutcome(id)
            }
        }
    }

    private suspend fun handleDownloadOutcome(id: Long, feedback: Boolean = false) {
        val pending = store.readPendingDownload()?.takeIf { it.id == id } ?: return
        when (withContext(Dispatchers.IO) { store.queryDownloadStatus(id) }) {
            null -> if (feedback) activity.snackError(R.string.update_check_failed)
            DownloadManager.STATUS_FAILED -> failDownload()
            DownloadManager.STATUS_SUCCESSFUL -> {
                if (validatingDownload) return
                validatingDownload = true
                try {
                    val result = withContext(Dispatchers.IO) {
                        store.validateDownloadedApk(pending)
                    }
                    verifiedApkFile = result.file
                    when (result.validation) {
                        ApkValidation.OK -> installVerifiedApk()
                        ApkValidation.MISSING_CHECKSUM -> showUnverifiedDialog()
                        ApkValidation.INVALID -> failDownload()
                    }
                } finally {
                    validatingDownload = false
                }
            }
            DownloadManager.STATUS_RUNNING, DownloadManager.STATUS_PENDING -> {
                if (feedback) activity.snack(R.string.update_download_in_progress)
            }
            DownloadManager.STATUS_PAUSED -> {
                if (feedback) activity.snack(R.string.update_download_paused)
            }
        }
    }

    fun registerReceivers() {
        // DOWNLOAD_COMPLETE 由其他应用发出，必须用 RECEIVER_EXPORTED
        ContextCompat.registerReceiver(
            activity, downloadCompleteReceiver,
            IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
            ContextCompat.RECEIVER_EXPORTED
        )
    }

    fun unregisterReceivers() {
        try {
            activity.unregisterReceiver(downloadCompleteReceiver)
        } catch (_: Exception) {
        }
    }

    fun resumePendingDownload(force: Boolean = false, feedback: Boolean = false) {
        activity.lifecycleScope.launch {
            val pending = store.readPendingDownload() ?: return@launch
            if (pending.version.isBlank()) {
                store.clearPersistedDownload()
                return@launch
            }
            // 目标版本已安装：安装包可能已被系统删除，静默清理即可
            if (isDownloadedVersionInstalled(pending.version, store.installedVersionName())) {
                store.clearPersistedDownload()
                return@launch
            }
            // 用户取消过安装授权：不要每次回到前台都重算整包哈希、重弹同一个框，
            // 否则只有一个退不出的中间态。重新触发走「检查更新」那条显式路径。
            if (!force && store.isInstallDeclined()) return@launch
            handleDownloadOutcome(pending.id, feedback = feedback)
        }
    }

    /** 用户主动检查更新：失败与「已是最新」都要有反馈。 */
    fun checkForUpdate() {
        activity.lifecycleScope.launch(Dispatchers.IO) {
            // 主动更新视为用户明确要求继续：解除「已取消安装授权」的抑制
            store.setInstallDeclined(false)
            // 已有下载产物：直接接着走安装流程。否则 presentUpdateDialog 里的「立即更新」
            // 会因为 hasActiveDownload() 为真而被静默跳过，用户点了没反应。
            if (store.readPendingDownload() != null) {
                withContext(Dispatchers.Main) {
                    resumePendingDownload(force = true, feedback = true)
                }
                return@launch
            }
            val release = UpdateChecker.checkLatest()
            withContext(Dispatchers.Main) {
                if (activity.isFinishing || activity.isDestroyed) return@withContext

                val current = store.installedVersionName()
                when {
                    current == null || release == null ->
                        activity.snackError(R.string.update_check_failed)
                    !UpdateChecker.isNewer(release.version, current) ->
                        // 结果内联到「更多」入口，不再弹底部提示
                        onUpToDate()
                    else -> whenResumed { presentUpdateDialog(release) }
                }
            }
        }
    }

    /** 界面回到 RESUMED 后再执行，避免在后台弹窗。 */
    private fun whenResumed(block: () -> Unit) {
        activity.lifecycleScope.launch {
            activity.lifecycle.withResumed { block() }
        }
    }

    private fun presentUpdateDialog(release: UpdateChecker.Release) {
        if (activity.isFinishing || activity.isDestroyed) return
        if (shownUpdateDialog?.isShowing == true) return

        val notes = release.notes.trim().ifEmpty { activity.getString(R.string.update_notes_fallback) }
        try {
            val dialog = MaterialAlertDialogBuilder(activity, R.style.ThemeOverlay_Player_Dialog)
                .setTitle(activity.getString(R.string.update_dialog_title, release.version))
                .setMessage(notes)
                .setPositiveButton(R.string.update_now) { _, _ -> downloadApk(release) }
                .setNegativeButton(R.string.cancel, null)
                .create()
            // 不响应点外部取消，避免残留触摸立刻关掉刚弹出的提示
            dialog.setCanceledOnTouchOutside(false)
            dialog.setOnDismissListener {
                if (shownUpdateDialog === dialog) shownUpdateDialog = null
            }
            shownUpdateDialog = dialog
            dialog.show()
            dialog.centerPromptText()
        } catch (e: Exception) {
            Log.w(TAG, "显示更新提示失败", e)
            activity.snackError(R.string.update_check_failed)
        }
    }

    private fun downloadApk(release: UpdateChecker.Release) {
        // 正在下载/已排队时不重复提示：系统下载通知会持续显示进度
        if (downloadBusy) return
        downloadBusy = true
        activity.lifecycleScope.launch {
            try {
                if (withContext(Dispatchers.IO) { store.hasActiveDownload() }) return@launch
                // 丢弃上次校验的副本，避免指向旧版本
                verifiedApkFile = null
                withContext(Dispatchers.IO) {
                    store.enqueueDownload(release.apkUrl, release.version, release.sha256)
                }
            } catch (e: Exception) {
                Log.w(TAG, "发起更新下载失败", e)
                failDownload()
            } finally {
                downloadBusy = false
            }
        }
    }

    private suspend fun failDownload() {
        activity.snackError(R.string.update_download_failed)
        store.clearPersistedDownload()
    }

    /** 缺少校验和的更新包按失败处理，并用弹窗说明原因（不能用一闪而过的提示）。 */
    private suspend fun showUnverifiedDialog() {
        store.clearPersistedDownload()
        whenResumed {
            if (activity.isFinishing || activity.isDestroyed) return@whenResumed
            MaterialAlertDialogBuilder(activity, R.style.ThemeOverlay_Player_Dialog)
                .setTitle(R.string.update_unverified_title)
                .setMessage(R.string.update_unverified)
                .setPositiveButton(R.string.confirm, null)
                .create()
                .also { dialog ->
                    dialog.show()
                    dialog.centerPromptText()
                }
        }
    }

    /** 无法调起系统安装器时给出可执行出路：跳到系统下载列表手动安装。 */
    private fun showInstallFailedDialog() {
        whenResumed {
            if (activity.isFinishing || activity.isDestroyed) return@whenResumed
            MaterialAlertDialogBuilder(activity, R.style.ThemeOverlay_Player_Dialog)
                .setTitle(R.string.update_install_failed_title)
                .setMessage(R.string.update_install_failed)
                .setPositiveButton(R.string.update_install_failed_action) { _, _ ->
                    try {
                        activity.startActivity(Intent(DownloadManager.ACTION_VIEW_DOWNLOADS))
                    } catch (_: Exception) {
                        // 系统下载页面不可用时忽略。
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .create()
                .also { dialog ->
                    dialog.show()
                    dialog.centerPromptText()
                }
        }
    }

    private suspend fun installVerifiedApk() {
        if (activity.isFinishing || activity.isDestroyed) return
        val file = verifiedApkFile?.takeIf { it.exists() && it.length() > 0L }
        if (file == null) {
            failDownload()
            return
        }
        // 界面已不可见时先不拉起安装器，等下次回到前台（resumePendingDownload）再继续
        if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (!activity.packageManager.canRequestPackageInstalls()) {
            requestInstallPermission()
            return
        }
        val uri = try {
            FileProvider.getUriForFile(
                activity,
                activity.packageName + FILE_PROVIDER_SUFFIX,
                file
            )
        } catch (e: Exception) {
            Log.w(TAG, "生成安装包 URI 失败", e)
            showInstallFailedDialog()
            return
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            installPermissionDialog?.dismiss()
            activity.startActivity(intent)
            // 已把安装流程交给系统：清掉下载状态，避免每次回前台重复拉起安装器
            store.clearPersistedDownload()
        } catch (e: Exception) {
            Log.w(TAG, "打开系统安装器失败", e)
            showInstallFailedDialog()
        }
    }

    private fun requestInstallPermission() =
        whenResumed { showInstallPermissionDialog() }

    private fun showInstallPermissionDialog() {
        if (activity.isFinishing || activity.isDestroyed) return
        if (installPermissionDialog?.isShowing == true) return
        try {
            // 只有点「去设置」才算接受引导；取消、返回键、点外部都记为已拒绝
            var wentToSettings = false
            val dialog = MaterialAlertDialogBuilder(activity, R.style.ThemeOverlay_Player_Dialog)
                .setTitle(R.string.update_install_permission_title)
                .setMessage(R.string.update_install_permission_message)
                .setPositiveButton(R.string.update_install_permission_action) { _, _ ->
                    wentToSettings = true
                    openInstallPermissionSettings()
                }
                .setNegativeButton(R.string.cancel, null)
                .create()
            dialog.setOnDismissListener {
                if (installPermissionDialog === dialog) installPermissionDialog = null
                if (!wentToSettings) {
                    activity.lifecycleScope.launch { store.setInstallDeclined(true) }
                }
            }
            installPermissionDialog = dialog
            dialog.show()
            dialog.centerPromptText()
        } catch (e: Exception) {
            // 弹窗失败是内部异常，交给日志；未记为拒绝，下次回前台会重新尝试
            Log.w(TAG, "显示安装权限提示失败", e)
        }
    }

    private fun openInstallPermissionSettings() {
        try {
            activity.startActivity(
                Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    "package:${activity.packageName}".toUri()
                )
            )
        } catch (e: Exception) {
            Log.w(TAG, "打开安装未知应用设置失败", e)
            showInstallFailedDialog()
        }
    }
}

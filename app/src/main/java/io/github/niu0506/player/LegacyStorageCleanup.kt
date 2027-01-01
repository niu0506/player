package io.github.niu0506.player

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import java.io.File

// 不支持旧版数据：首次启动新存储时一次性清掉旧数据库、旧偏好与旧副本目录。

internal object LegacyStorageCleanup {
    private const val TAG = "LegacyStorageCleanup"

    private val LEGACY_DATABASES = listOf(
        "player.db", "player.db-wal", "player.db-shm", "player.db-journal",
    )
    private val LEGACY_PREFS = listOf("appearance", "gesture_settings", "update_download")
    private val LEGACY_DIRS = listOf("external_media", "pending_deletes")

    suspend fun purgeIfNeeded(context: Context) {
        val appContext = context.applicationContext
        val settings = SettingsStore(appContext)
        if (runCatching { settings.isLegacyPurged() }.getOrDefault(false)) return
        runCatching {
            for (name in LEGACY_DATABASES) {
                appContext.deleteDatabase(name)
            }
            for (name in LEGACY_DIRS) {
                File(appContext.filesDir, name).deleteRecursively()
            }
            val prefsDir = File(File(appContext.applicationInfo.dataDir, "shared_prefs"), "")
            for (name in LEGACY_PREFS) {
                appContext.getSharedPreferences(name, Context.MODE_PRIVATE).edit { clear() }
                File(prefsDir, "$name.xml").delete()
            }
            ExternalMediaStore.releaseAllPersistedReadPermissions(appContext)
            settings.markLegacyPurged()
        }.onFailure { Log.w(TAG, "清理旧版存储失败", it) }
    }
}

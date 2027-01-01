package io.github.niu0506.player

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

// 设置偏好：除启动前必须同步读取的主题外，全部统一放在 Preferences DataStore。

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "settings")

/** 类型化设置存储：亮度偏好、更新下载登记与存储初始化标记。 */
internal class SettingsStore(context: Context) {
    private val appContext = context.applicationContext

    private object Keys {
        val BRIGHTNESS = floatPreferencesKey("manual_brightness")
        val DOWNLOAD_ID = longPreferencesKey("download_id")
        val DOWNLOAD_VERSION = stringPreferencesKey("download_version")
        val DOWNLOAD_SHA256 = stringPreferencesKey("download_sha256")
        val INSTALL_DECLINED = booleanPreferencesKey("install_declined")
        val LEGACY_PURGED = booleanPreferencesKey("legacy_purged")
    }

    private val dataStore get() = appContext.settingsDataStore

    suspend fun manualBrightness(): Float? = dataStore.data.first()[Keys.BRIGHTNESS]

    suspend fun setManualBrightness(value: Float?) {
        dataStore.edit { prefs ->
            if (value == null) prefs.remove(Keys.BRIGHTNESS) else prefs[Keys.BRIGHTNESS] = value
        }
    }

    suspend fun readPendingDownload(): PendingDownload? {
        val prefs = dataStore.data.first()
        val id = prefs[Keys.DOWNLOAD_ID] ?: return null
        if (id < 0L) return null
        return PendingDownload(
            id = id,
            version = prefs[Keys.DOWNLOAD_VERSION].orEmpty(),
            sha256 = parseSha256Digest(prefs[Keys.DOWNLOAD_SHA256]),
        )
    }

    suspend fun savePendingDownload(pending: PendingDownload) {
        dataStore.edit { prefs ->
            prefs[Keys.DOWNLOAD_ID] = pending.id
            prefs[Keys.DOWNLOAD_VERSION] = pending.version
            prefs[Keys.DOWNLOAD_SHA256] = pending.sha256.orEmpty()
        }
    }

    suspend fun clearPendingDownload() {
        dataStore.edit { prefs ->
            prefs.remove(Keys.DOWNLOAD_ID)
            prefs.remove(Keys.DOWNLOAD_VERSION)
            prefs.remove(Keys.DOWNLOAD_SHA256)
            // 抑制标记不能比它所属的那次下载活得更久
            prefs.remove(Keys.INSTALL_DECLINED)
        }
    }

    suspend fun isInstallDeclined(): Boolean =
        dataStore.data.first()[Keys.INSTALL_DECLINED] ?: false

    suspend fun setInstallDeclined(declined: Boolean) {
        dataStore.edit { prefs ->
            if (declined) prefs[Keys.INSTALL_DECLINED] = true else prefs.remove(Keys.INSTALL_DECLINED)
        }
    }

    suspend fun isLegacyPurged(): Boolean = dataStore.data.first()[Keys.LEGACY_PURGED] ?: false

    suspend fun markLegacyPurged() {
        dataStore.edit { it[Keys.LEGACY_PURGED] = true }
    }
}

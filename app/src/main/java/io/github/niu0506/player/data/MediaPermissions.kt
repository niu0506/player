// 媒体库读取权限判定。
package io.github.niu0506.player.data

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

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

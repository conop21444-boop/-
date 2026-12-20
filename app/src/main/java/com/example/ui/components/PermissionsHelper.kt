package com.example.ui.components

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.ContextCompat
import android.Manifest

data class PermissionSnapshot(
    val hasOverlay: Boolean,
    val hasNotifications: Boolean
) {
    val allReady: Boolean get() = hasOverlay && hasNotifications
}

object PermissionsHelper {
    fun snapshot(context: Context): PermissionSnapshot {
        val overlay = Settings.canDrawOverlays(context)
        val notif = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        return PermissionSnapshot(
            hasOverlay = overlay,
            hasNotifications = notif
        )
    }

    fun createOverlaySettingsIntent(context: Context): Intent = Intent(
        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
        Uri.parse("package:${context.packageName}")
    )
}

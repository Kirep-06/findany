package com.findany.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.net.toUri
import com.findany.app.R

internal class StorageAccess(
    private val activity: ComponentActivity,
    onChanged: (Boolean) -> Unit,
) {
    private val readPermission = Manifest.permission.READ_EXTERNAL_STORAGE
    private val permissionRequest = activity.registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { onChanged(hasAccess()) }

    fun hasAccess(): Boolean = hasStorageAccess(activity)

    fun request() {
        val appUri = "package:${activity.packageName}".toUri()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            openSettings(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, appUri),
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
            )
        } else {
            // Share the Android 10 prompt history between the launcher and picker.
            val name = MainActivity::class.java.name.removePrefix("${activity.packageName}.")
            val preferences = activity.getSharedPreferences(name, Context.MODE_PRIVATE)
            if (preferences.getBoolean("asked_for_read_permission", false) &&
                !activity.shouldShowRequestPermissionRationale(readPermission)
            ) {
                openSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appUri))
            } else {
                preferences.edit().putBoolean("asked_for_read_permission", true).apply()
                permissionRequest.launch(readPermission)
            }
        }
    }

    private fun openSettings(vararg intents: Intent) {
        for (intent in intents) {
            try {
                activity.startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                continue
            }
        }
        Toast.makeText(activity, R.string.permission_settings_unavailable, Toast.LENGTH_SHORT).show()
    }
}

internal fun hasStorageAccess(context: Context): Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
    Environment.isExternalStorageManager()
} else {
    context.checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
}

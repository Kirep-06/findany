package com.findany.app.ui

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.findany.app.FindAnyApp
import com.findany.app.R
import com.findany.app.ui.screen.IndexScreen
import com.findany.app.ui.screen.PermissionScreen

private val lightColors = lightColorScheme(
    primary = Color(0xFF007AFF),
    onPrimary = Color(0xFF071C31),
    background = Color(0xFFF3F5F8),
    surface = Color.White,
    surfaceVariant = Color(0xFFEFF2F6),
    primaryContainer = Color(0xFFD7F5DF),
    onPrimaryContainer = Color(0xFF164F2B),
)

private val darkColors = darkColorScheme(
    primary = Color(0xFF007AFF),
    onPrimary = Color(0xFF071C31),
    background = Color(0xFF16181D),
    surface = Color(0xFF20232A),
    surfaceVariant = Color(0xFF2A2E36),
    primaryContainer = Color(0xFF203D2B),
    onPrimaryContainer = Color(0xFFB7E8C2),
)

class MainActivity : ComponentActivity() {
    private var storageGranted by mutableStateOf(false)
    private val requestReadPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { storageGranted = hasStorageAccess() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        storageGranted = hasStorageAccess()
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColors else lightColors) {
                if (storageGranted) {
                    val indexManager = (application as FindAnyApp).container.indexManager
                    val state by indexManager.state.collectAsStateWithLifecycle()
                    var attempt by remember { mutableIntStateOf(0) }
                    LaunchedEffect(attempt) {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                            if (hasStorageAccess()) indexManager.ensureIndexed()
                        }
                    }
                    IndexScreen(state, onRetry = { attempt++ })
                } else {
                    PermissionScreen(onRequestAccess = ::requestStorageAccess)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        storageGranted = hasStorageAccess()
    }

    private fun hasStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            checkSelfPermission(Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
        }
    }

    private fun requestStorageAccess() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            openStorageSettings(
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, "package:$packageName".toUri()),
                Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION),
            )
        } else if (getPreferences(MODE_PRIVATE).getBoolean("asked_for_read_permission", false) &&
            !shouldShowRequestPermissionRationale(Manifest.permission.READ_EXTERNAL_STORAGE)
        ) {
            openStorageSettings(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
        } else {
            getPreferences(MODE_PRIVATE).edit().putBoolean("asked_for_read_permission", true).apply()
            requestReadPermission.launch(Manifest.permission.READ_EXTERNAL_STORAGE)
        }
    }

    private fun openStorageSettings(vararg intents: Intent) {
        for (intent in intents) {
            try {
                startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                continue
            }
        }
        Toast.makeText(this, R.string.permission_settings_unavailable, Toast.LENGTH_SHORT).show()
    }
}

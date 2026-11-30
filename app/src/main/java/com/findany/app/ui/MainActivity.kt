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
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.findany.app.FindAnyApp
import com.findany.app.R
import com.findany.app.ui.screen.PermissionScreen
import com.findany.app.ui.screen.SearchScreen
import com.findany.app.ui.theme.FindAnyTheme

class MainActivity : ComponentActivity() {
    private var storageGranted by mutableStateOf(false)
    private val container get() = (application as FindAnyApp).container
    private val searchModel: SearchViewModel by viewModels {
        viewModelFactory {
            initializer { SearchViewModel(container.searchRepository, container.indexManager, createSavedStateHandle()) }
        }
    }
    private val requestReadPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { storageGranted = hasStorageAccess() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        storageGranted = hasStorageAccess()
        setContent {
            FindAnyTheme {
                if (storageGranted) {
                    LaunchedEffect(Unit) {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                            if (hasStorageAccess()) container.indexManager.ensureIndexed()
                        }
                    }
                    SearchScreen(searchModel)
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

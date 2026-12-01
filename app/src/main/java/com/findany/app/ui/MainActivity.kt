package com.findany.app.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.findany.app.FindAnyApp
import com.findany.app.ui.screen.PermissionScreen
import com.findany.app.ui.screen.SearchScreen
import com.findany.app.ui.screen.SettingsScreen
import com.findany.app.ui.theme.FindAnyTheme

class MainActivity : ComponentActivity() {
    private var storageGranted by mutableStateOf(false)
    private var settingsOpen by mutableStateOf(false)
    private var focusSearchRequest by mutableIntStateOf(0)
    private val container get() = (application as FindAnyApp).container
    private val searchModel: SearchViewModel by viewModels {
        viewModelFactory {
            initializer { SearchViewModel(container.searchRepository, container.indexManager, createSavedStateHandle()) }
        }
    }
    private val storageAccess = StorageAccess(this) { storageGranted = it }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settingsOpen = savedInstanceState?.getBoolean(STATE_SETTINGS_OPEN) == true
        if (savedInstanceState == null) handleSearchIntent(intent)
        enableEdgeToEdge()
        storageGranted = storageAccess.hasAccess()
        setContent {
            FindAnyTheme {
                if (storageGranted) {
                    LaunchedEffect(Unit) {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                            if (storageAccess.hasAccess()) container.keepIndexCurrent()
                        }
                    }
                    if (settingsOpen) SettingsScreen(searchModel, onBack = { settingsOpen = false })
                    else SearchScreen(
                        searchModel,
                        onSettings = { settingsOpen = true },
                        focusSearchRequest = focusSearchRequest,
                    )
                } else {
                    PermissionScreen(onRequestAccess = storageAccess::request)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleSearchIntent(intent)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_SETTINGS_OPEN, settingsOpen)
    }

    override fun onResume() {
        super.onResume()
        storageGranted = storageAccess.hasAccess()
    }

    private fun handleSearchIntent(intent: Intent) {
        if (intent.getBooleanExtra(EXTRA_FOCUS_SEARCH, false)) {
            settingsOpen = false
            focusSearchRequest++
        }
    }

    companion object {
        internal const val EXTRA_FOCUS_SEARCH = "com.findany.app.extra.FOCUS_SEARCH"
        private const val STATE_SETTINGS_OPEN = "settingsOpen"
    }
}

package com.findany.app.provider

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.findany.app.FindAnyApp
import com.findany.app.R
import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.SHIZUKU_SOURCE
import com.findany.app.ui.SearchViewModel
import com.findany.app.ui.StorageAccess
import com.findany.app.ui.screen.PermissionScreen
import com.findany.app.ui.screen.PickerSelection
import com.findany.app.ui.screen.SearchScreen
import com.findany.app.ui.theme.FindAnyTheme
import kotlinx.coroutines.launch

class PickerActivity : ComponentActivity() {
    private var storageGranted by mutableStateOf(false)
    private var returning by mutableStateOf(false)
    private val container get() = (application as FindAnyApp).container
    private val storageAccess = StorageAccess(this) { storageGranted = it }
    private val allowMultiple by lazy { intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) }
    private val searchModel: SearchViewModel by viewModels {
        viewModelFactory {
            initializer {
                val mime = PickerMimeFilter.fromIntentType(intent.type, intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
                SearchViewModel(container.searchRepository, container.indexManager, createSavedStateHandle(), mime)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent.action != Intent.ACTION_GET_CONTENT) {
            finish()
            return
        }
        enableEdgeToEdge()
        storageGranted = storageAccess.hasAccess()
        setContent {
            FindAnyTheme {
                if (storageGranted) {
                    LaunchedEffect(Unit) {
                        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                            if (storageAccess.hasAccess()) container.keepIndexCurrent(quickScanFirst = true)
                        }
                    }
                    SearchScreen(
                        searchModel,
                        PickerSelection(
                            allowMultiple = allowMultiple,
                            returning = returning,
                            onFileClick = { entry ->
                                if (allowMultiple) searchModel.toggleFile(entry)
                                else returnFiles(listOf(entry))
                            },
                            onConfirm = { returnFiles(searchModel.selection.value) },
                            onCancel = ::finish,
                        ),
                    )
                } else {
                    PermissionScreen(onRequestAccess = storageAccess::request)
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        storageGranted = storageAccess.hasAccess()
    }

    private fun returnFiles(entries: List<FileEntryEntity>) {
        if (returning || entries.isEmpty()) return
        returning = true
        lifecycleScope.launch {
            try {
                val invalid = mutableSetOf<String>()
                val uris = entries.mapNotNull { entry ->
                    searchModel.uriForAction(this@PickerActivity, entry)
                        .also { if (it == null) invalid.add(entry.path) }
                }.distinct()
                if (invalid.isNotEmpty()) {
                    searchModel.removeSelections(invalid)
                    val message = if (entries.any { it.path in invalid && it.sourceType == SHIZUKU_SOURCE }) {
                        R.string.shizuku_file_unavailable
                    } else R.string.file_unavailable
                    Toast.makeText(this@PickerActivity, message, Toast.LENGTH_SHORT).show()
                    return@launch
                }
                if (!isFinishing) {
                    setResult(RESULT_OK, resultIntent(uris, entries))
                    finish()
                }
            } finally {
                returning = false
            }
        }
    }

    private fun resultIntent(uris: List<Uri>, entries: List<FileEntryEntity>): Intent =
        Intent().addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply {
            data = uris.singleOrNull()
            if (allowMultiple) {
                val types = entries.map { fileMimeType(it.extension) }.distinct().toTypedArray()
                clipData = ClipData(getString(R.string.picker_title), types, ClipData.Item(uris.first())).apply {
                    uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
            }
        }
}

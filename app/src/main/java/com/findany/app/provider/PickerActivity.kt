package com.findany.app.provider

import android.content.ClipData
import android.content.Intent
import android.database.sqlite.SQLiteException
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import android.os.TransactionTooLargeException
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.annotation.StringRes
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
import com.findany.app.data.indexer.fileExtension
import com.findany.app.data.shizuku.RelayQuotaException
import com.findany.app.data.shizuku.ShizukuRelayCache
import com.findany.app.ui.SearchViewModel
import com.findany.app.ui.StorageAccess
import com.findany.app.ui.messageRes
import com.findany.app.ui.screen.PermissionScreen
import com.findany.app.ui.screen.PickerSelection
import com.findany.app.ui.screen.SearchScreen
import com.findany.app.ui.theme.FindAnyTheme
import java.io.File
import java.io.IOException
import java.nio.file.DirectoryIteratorException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class PickerActivity : ComponentActivity() {
    private var storageGranted by mutableStateOf(false)
    private var returning by mutableStateOf(false)
    private var returnJob: Job? = null
    private val container get() = (application as FindAnyApp).container
    private val storageAccess = StorageAccess(this) { storageGranted = it }
    private val allowMultiple by lazy { intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false) }
    private val pickerMime by lazy {
        PickerMimeFilter.fromIntentType(intent.type, intent.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
    }
    private val searchModel: SearchViewModel by viewModels {
        viewModelFactory {
            initializer {
                SearchViewModel(container.searchRepository, container.indexManager, createSavedStateHandle(), pickerMime)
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
                            onFileClick = { entry -> returnFiles(listOf(entry)) },
                            onConfirm = { returnFiles(searchModel.selection.value) },
                            onCancel = {
                                returnJob?.cancel()
                                finish()
                            },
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
        returnJob = lifecycleScope.launch {
            try {
                deliverFiles(entries)
            } catch (error: SubmissionError) {
                searchModel.removeSelections(error.rejectedPaths)
                showError(error.messageRes)
            } catch (error: RelayQuotaException) {
                showError(error.messageRes())
            } catch (_: IOException) {
                showError(R.string.picker_delivery_failed)
            } catch (_: DirectoryIteratorException) {
                showError(R.string.picker_delivery_failed)
            } catch (_: SecurityException) {
                showError(R.string.picker_delivery_failed)
            } catch (_: SQLiteException) {
                showError(R.string.picker_delivery_failed)
            } finally {
                returning = false
            }
        }
    }

    private suspend fun deliverFiles(entries: List<FileEntryEntity>) = withContext(Dispatchers.IO) {
        if (entries.size > (if (allowMultiple) PickerPolicy.maxSelection else 1)) {
            throw SubmissionError(R.string.picker_payload_limit)
        }
        val rejected = PickerPolicy.rejectedPaths(entries, pickerMime)
        if (rejected.isNotEmpty()) throw SubmissionError(R.string.picker_mime_mismatch, rejected)

        val repository = container.searchRepository
        val label = getString(R.string.picker_title)
        val estimates = entries.map { entry ->
            ensureActive()
            if (entry.sourceType == SHIZUKU_SOURCE) {
                Uri.Builder().scheme("content").authority("$packageName.fileprovider").apply {
                    ShizukuRelayCache.estimatedSegments(File(entry.path).name).forEach { appendPath(it) }
                }.build()
            } else {
                repository.uriForAction(this@PickerActivity, entry) ?: throw unavailable(entry)
            }
        }
        val types = entries.zip(estimates).map { (entry, uri) -> checkedMime(entry, uri) }.distinct()
        if (!PickerPolicy.fitsBinderBudget(estimates.map(Uri::toString), types, label, allowMultiple)) {
            throw SubmissionError(R.string.picker_payload_limit)
        }

        val relaySizes = entries.filter { it.sourceType == SHIZUKU_SOURCE }.map { it.size }
        container.relayCache.beginBatch(relaySizes).use { batch ->
            val uris = entries.zip(estimates).map { (entry, estimate) ->
                ensureActive()
                if (entry.sourceType != SHIZUKU_SOURCE) estimate
                else repository.uriForAction(this@PickerActivity, entry, batch) ?: throw unavailable(entry)
            }
            val actualTypes = entries.zip(uris).map { (entry, uri) ->
                if (entry.sourceType == SHIZUKU_SOURCE &&
                    container.relayCache.resolve(uri.pathSegments) { container.shizuku.currentScope?.filePath(it) != null } == null
                ) throw unavailable(entry)
                checkedMime(entry, uri)
            }.distinct()
            val result = resultIntent(uris.distinct(), actualTypes, label)
            val parcel = Parcel.obtain()
            try {
                result.writeToParcel(parcel, 0)
                if (parcel.dataSize() > PickerPolicy.binderBudgetBytes) {
                    throw SubmissionError(R.string.picker_payload_limit)
                }
            } finally {
                parcel.recycle()
            }
            withContext(Dispatchers.Main) {
                ensureActive()
                if (isFinishing) return@withContext
                entries.firstOrNull(repository::isCurrentlyIgnored)?.let { throw unavailable(it) }
                submitResult(result)
                batch.commit()
            }
        }
    }

    private fun checkedMime(entry: FileEntryEntity, uri: Uri): String {
        val extension = fileExtension(uri.lastPathSegment.orEmpty())
        val type = fileMimeType(extension)
        if (pickerMime?.matchesType(type) == false) {
            throw SubmissionError(R.string.picker_mime_mismatch, setOf(entry.path))
        }
        return type
    }

    private fun submitResult(result: Intent) {
        var delivered = false
        try {
            setResult(RESULT_OK, result)
            finish()
            delivered = isFinishing
        } catch (_: TransactionTooLargeException) {
            throw SubmissionError(R.string.picker_payload_limit)
        } catch (_: RuntimeException) {
            throw SubmissionError(R.string.picker_delivery_failed)
        } finally {
            if (!delivered) setResult(RESULT_CANCELED)
        }
        if (!delivered) throw SubmissionError(R.string.picker_delivery_failed)
    }

    private fun unavailable(entry: FileEntryEntity) = SubmissionError(
        if (entry.sourceType == SHIZUKU_SOURCE) R.string.shizuku_file_unavailable else R.string.file_unavailable,
        setOf(entry.path),
    )

    private fun showError(@StringRes message: Int) {
        if (!isFinishing) Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    private class SubmissionError(val messageRes: Int, val rejectedPaths: Set<String> = emptySet()) : Exception()

    private fun resultIntent(uris: List<Uri>, types: List<String>, label: String): Intent =
        Intent().addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply {
            data = uris.singleOrNull()
            if (allowMultiple) {
                clipData = ClipData(label, types.toTypedArray(), ClipData.Item(uris.first())).apply {
                    uris.drop(1).forEach { addItem(ClipData.Item(it)) }
                }
            }
        }
}

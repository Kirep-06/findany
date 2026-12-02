package com.findany.app.provider

import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.indexer.fileExtension
import java.io.File

internal object PickerPolicy {
    const val maxSelection = 100
    const val binderBudgetBytes = 256 * 1024

    fun toggleSelection(selected: List<FileEntryEntity>, entry: FileEntryEntity): List<FileEntryEntity>? =
        when {
            selected.any { it.path == entry.path } -> selected.filterNot { it.path == entry.path }
            selected.size < maxSelection -> selected + entry
            else -> null
        }

    fun rejectedPaths(
        entries: List<FileEntryEntity>,
        mime: PickerMimeFilter?,
        mimeForExtension: (String) -> String = { fileMimeType(it) },
    ): Set<String> = buildSet {
        for (entry in entries) {
            if (entry.isDir || mime?.matches(fileExtension(File(entry.path).name), mimeForExtension) == false) {
                add(entry.path)
            }
        }
    }

    fun fitsBinderBudget(uris: List<String>, types: List<String>, label: String, multiple: Boolean): Boolean {
        if (uris.isEmpty() || uris.size > (if (multiple) maxSelection else 1)) return false
        // Allow for UTF-16, URI representations, alignment, parcel headers and framework fields.
        fun uriBytes(uri: String) = 256L + 4L * uri.length
        var bytes = 4_096L
        if (uris.size == 1) bytes += uriBytes(uris.single()) // Intent.data
        if (multiple) {
            bytes += 64L + 2L * label.length
            bytes += types.sumOf { 32L + 2L * it.length }
            bytes += uris.sumOf(::uriBytes) // ClipData items
        }
        return bytes <= binderBudgetBytes
    }
}

package com.findany.app.data.search

import com.findany.app.data.db.FileEntryEntity
import com.findany.app.data.db.LOCAL_SOURCE
import com.findany.app.data.db.SHIZUKU_SOURCE

internal enum class SearchSource(val sourceType: Int?) {
    All(null),
    PublicStorage(LOCAL_SOURCE),
    AppDirectories(SHIZUKU_SOURCE),
}

internal enum class SearchSort { Modified, Size, Name }

internal data class SearchOptions(
    val category: Int? = null,
    val modifiedSince: Long? = null,
    val source: SearchSource = SearchSource.All,
    val sort: SearchSort = SearchSort.Modified,
) {
    fun matchesPathEntry(entry: FileEntryEntity, matchesExtension: ((String) -> Boolean)?): Boolean =
        (source.sourceType == null || source.sourceType == entry.sourceType) &&
            (entry.isDir || ((category == null || entry.category == category) &&
                (modifiedSince == null || entry.lastModified >= modifiedSince) &&
                matchesExtension?.invoke(entry.extension) != false))

    fun pathOrder(): Comparator<FileEntryEntity> {
        val directoriesFirst = compareByDescending<FileEntryEntity> { it.isDir }
        return when (sort) {
            SearchSort.Modified -> directoriesFirst.thenByDescending { it.lastModified }
            SearchSort.Size -> directoriesFirst.thenByDescending { it.size }
            SearchSort.Name -> directoriesFirst.thenBy { it.nameLower }
        }.thenBy { it.path }
    }
}

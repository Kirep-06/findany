package com.findany.app.data.db

import com.findany.app.data.search.SearchQueryParser
import com.findany.app.data.search.SearchSort
import com.findany.app.data.search.SearchSource
import java.sql.Connection
import java.sql.ResultSet

internal fun <T> Connection.queryFileEntries(
    input: String,
    sort: SearchSort = SearchSort.Modified,
    category: Int? = null,
    modifiedSince: Long? = null,
    extensions: String? = null,
    includeShizuku: Boolean = false,
    source: SearchSource = SearchSource.All,
    readResults: (ResultSet) -> T,
): T {
    val parsed = SearchQueryParser.parse(input)
    val sql = when (sort) {
        SearchSort.Modified -> FILE_NAME_SEARCH
        SearchSort.Size -> FILE_SIZE_SEARCH
        SearchSort.Name -> FILE_AZ_SEARCH
    }
    return prepareStatement(sql).use { statement ->
        // JDBC binds named SQLite parameters in the order they first appear in FileDao.
        statement.setBoolean(1, includeShizuku)
        statement.setObject(2, source.sourceType)
        repeat(5) { statement.setString(it + 3, parsed.includeTokens.getOrNull(it)) }
        repeat(3) { statement.setString(it + 8, parsed.excludeTokens.getOrNull(it)) }
        statement.setObject(11, category)
        statement.setObject(12, modifiedSince)
        statement.setString(13, extensions)
        statement.setString(14, parsed.encodedExtensions)
        statement.setObject(15, parsed.minSizeBytes)
        statement.setObject(16, parsed.maxSizeBytes)
        statement.executeQuery().use(readResults)
    }
}

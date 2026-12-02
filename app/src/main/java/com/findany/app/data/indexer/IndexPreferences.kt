package com.findany.app.data.indexer

import android.content.Context
import androidx.core.content.edit
import com.findany.app.data.shizuku.ShizukuWhitelist
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TS_CATEGORIES_CORRECTED = "ts_categories_corrected"

internal data class ShizukuDirectories(
    val scanAll: Boolean,
    val enabledPresets: Set<String>,
    val customRoots: Set<String>,
) {
    val relativeRoots get() = if (scanAll) emptyList() else
        ShizukuWhitelist.presets.filter { it.id in enabledPresets }.map { it.relativePath } + customRoots.sorted()
}

internal class IndexPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("index_preferences", Context.MODE_PRIVATE)
    private val ignored = MutableStateFlow(readPaths("ignored_directories"))
    val ignoredDirectories = ignored.asStateFlow()
    private val lastScan = MutableStateFlow(prefs.getLong("last_scan", 0L))
    val lastScanTime = lastScan.asStateFlow()
    private val chatIndex = MutableStateFlow(prefs.getBoolean("shizuku_enabled", false))
    val shizukuEnabled = chatIndex.asStateFlow()
    private val shizukuSettings = MutableStateFlow(
        ShizukuDirectories(
            scanAll = prefs.getBoolean("shizuku_scan_all", false),
            enabledPresets = prefs.getStringSet("shizuku_enabled_presets", null)?.toSet()
                ?: ShizukuWhitelist.presets.mapTo(HashSet()) { it.id },
            customRoots = readPaths("shizuku_custom_roots").filterTo(HashSet(), ShizukuWhitelist::isValidCustomRoot),
        ),
    )
    val shizukuDirectories = shizukuSettings.asStateFlow()

    val appliedIgnoredDirectories get() = readPaths("applied_ignored_directories")
    val hasPinyinIndex get() = prefs.getBoolean("pinyin_index_v1", false)
    val hasCorrectedTsCategories get() = prefs.getBoolean(TS_CATEGORIES_CORRECTED, false)
    var metadataCursor: String
        get() = prefs.getString("metadata_cursor", "").orEmpty()
        set(value) { prefs.edit { putString("metadata_cursor", value) } }

    fun setShizukuEnabled(enabled: Boolean) {
        prefs.edit { putBoolean("shizuku_enabled", enabled) }
        chatIndex.value = enabled
    }

    fun setShizukuDirectories(settings: ShizukuDirectories) {
        prefs.edit {
            putBoolean("shizuku_scan_all", settings.scanAll)
            putStringSet("shizuku_enabled_presets", settings.enabledPresets)
            putStringSet("shizuku_custom_roots", settings.customRoots)
        }
        shizukuSettings.value = settings
    }

    fun setIgnored(paths: Set<String>) {
        prefs.edit { putStringSet("ignored_directories", paths) }
        ignored.value = paths
    }

    fun recordPinyinIndex() {
        prefs.edit { putBoolean("pinyin_index_v1", true) }
    }

    fun recordTsCategoryCorrection() {
        prefs.edit { putBoolean(TS_CATEGORIES_CORRECTED, true) }
    }

    fun recordScan(paths: Set<String>) {
        val now = System.currentTimeMillis()
        prefs.edit {
            putStringSet("applied_ignored_directories", paths)
            putLong("last_scan", now)
        }
        lastScan.value = now
    }

    private fun readPaths(key: String): Set<String> = prefs.getStringSet(key, null).orEmpty().toSet()
}

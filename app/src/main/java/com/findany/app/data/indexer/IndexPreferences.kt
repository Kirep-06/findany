package com.findany.app.data.indexer

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal class IndexPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("index_preferences", Context.MODE_PRIVATE)
    private val ignored = MutableStateFlow(readPaths("ignored_directories"))
    val ignoredDirectories = ignored.asStateFlow()
    private val lastScan = MutableStateFlow(prefs.getLong("last_scan", 0L))
    val lastScanTime = lastScan.asStateFlow()
    private val chatIndex = MutableStateFlow(prefs.getBoolean("shizuku_enabled", false))
    val shizukuEnabled = chatIndex.asStateFlow()

    val appliedIgnoredDirectories get() = readPaths("applied_ignored_directories")
    val hasPinyinIndex get() = prefs.getBoolean("pinyin_index_v1", false)

    fun setShizukuEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("shizuku_enabled", enabled).apply()
        chatIndex.value = enabled
    }

    fun setIgnored(paths: Set<String>) {
        prefs.edit().putStringSet("ignored_directories", paths).apply()
        ignored.value = paths
    }

    fun recordPinyinIndex() {
        prefs.edit().putBoolean("pinyin_index_v1", true).apply()
    }

    fun recordScan(paths: Set<String>) {
        val now = System.currentTimeMillis()
        prefs.edit().putStringSet("applied_ignored_directories", paths).putLong("last_scan", now).apply()
        lastScan.value = now
    }

    private fun readPaths(key: String): Set<String> = prefs.getStringSet(key, null).orEmpty().toSet()
}

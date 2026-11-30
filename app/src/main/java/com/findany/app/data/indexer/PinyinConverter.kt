package com.findany.app.data.indexer

internal data class PinyinName(val full: String, val initials: String)

internal object PinyinConverter {
    private const val firstHan = '\u4E00'
    private const val lastHan = '\u9FFF'
    private val readings by lazy {
        arrayOfNulls<String>(lastHan - firstHan + 1).apply {
            gb2312Pinyin.lineSequence().filter(String::isNotEmpty).forEach { group ->
                val separator = group.indexOf(':')
                val syllable = group.substring(0, separator)
                for (index in separator + 1 until group.length) {
                    this[group[index] - firstHan] = syllable
                }
            }
        }
    }

    fun syllable(char: Char): String? =
        if (char in firstHan..lastHan) readings[char - firstHan] else null

    fun convert(name: String): PinyinName {
        if (name.none { syllable(it) != null }) return PinyinName("", "")
        val full = StringBuilder(name.length)
        val initials = StringBuilder(name.length)
        for (char in name) {
            val pinyin = syllable(char)
            val lower = pinyin ?: char.lowercase()
            full.append(lower)
            if (pinyin == null) initials.append(lower) else initials.append(pinyin[0])
        }
        return PinyinName(full.toString(), initials.toString())
    }
}

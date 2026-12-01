package com.findany.app.data.search

internal data class ParsedSearchQuery(
    val includeTokens: List<String> = emptyList(),
    val excludeTokens: List<String> = emptyList(),
    val extensions: Set<String> = emptySet(),
    // Bounds are inclusive so SQL can compare integer byte counts directly.
    val minSizeBytes: Long? = null,
    val maxSizeBytes: Long? = null,
) {
    val encodedExtensions: String?
        get() = extensions.takeIf { it.isNotEmpty() }?.joinToString("/", prefix = "/", postfix = "/")
}

internal object SearchQueryParser {
    private val sizeExpression = Regex("([<>]=?)([0-9]+)(b|kb?|mb?|gb?)")

    fun parse(input: String): ParsedSearchQuery {
        val include = mutableListOf<String>()
        val exclude = mutableListOf<String>()
        val extensions = mutableSetOf<String>()
        var min: Long? = null
        var max: Long? = null

        for (word in searchWords(input)) {
            if (word.startsWith('-') && word.length > 1) {
                if (exclude.size < 3) exclude.add(word.drop(1))
                continue
            }
            if (word.startsWith("ext:")) {
                val parsed = word.substringAfter(':').split(',').map { it.trimStart('.') }
                if (parsed.all { it.isNotEmpty() && it.none { char -> char in "./\\:" } }) {
                    extensions.addAll(parsed)
                    continue
                }
            }
            val comparison = sizeExpression.matchEntire(word)
            if (comparison != null) {
                val (operator, amount, unit) = comparison.destructured
                val multiplier = when (unit.first()) {
                    'k' -> 1L shl 10
                    'm' -> 1L shl 20
                    'g' -> 1L shl 30
                    else -> 1L
                }
                val number = amount.toLongOrNull()
                if (number != null && number <= Long.MAX_VALUE / multiplier) {
                    val bytes = number * multiplier
                    when (operator) {
                        ">" -> {
                            if (bytes == Long.MAX_VALUE) {
                                min = Long.MAX_VALUE
                                max = minOf(max ?: Long.MAX_VALUE, Long.MAX_VALUE - 1)
                            } else min = maxOf(min ?: 0, bytes + 1)
                        }
                        ">=" -> min = maxOf(min ?: 0, bytes)
                        "<" -> max = minOf(max ?: Long.MAX_VALUE, bytes - 1)
                        "<=" -> max = minOf(max ?: Long.MAX_VALUE, bytes)
                    }
                    continue
                }
            }
            if (include.size < 5) include.add(word)
        }

        return ParsedSearchQuery(include, exclude, extensions, min, max)
    }
}

internal fun searchWords(input: String): Sequence<String> =
    input.lowercase().splitToSequence(searchWhitespace).filter(String::isNotEmpty)

private val searchWhitespace = Regex("[\\s\\p{Z}]+")

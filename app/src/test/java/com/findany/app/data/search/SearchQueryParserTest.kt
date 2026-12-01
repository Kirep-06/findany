package com.findany.app.data.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchQueryParserTest {
    @Test
    fun normalizesWordsAndCapsPositiveAndNegativeTermsIndependently() {
        val parsed = SearchQueryParser.parse(" 	A -DRAFT 简历　JL -旧版 d e f -临时 -ignore ext:PDF")
        assertEquals(listOf("a", "简历", "jl", "d", "e"), parsed.includeTokens)
        assertEquals(listOf("draft", "旧版", "临时"), parsed.excludeTokens)
        assertEquals(setOf("pdf"), parsed.extensions)
    }

    @Test
    fun combinesAndDeduplicatesNormalizedExtensionLists() {
        val parsed = SearchQueryParser.parse("EXT:.PDF ext:Doc,.DOCX,pdf report")
        assertEquals(setOf("pdf", "doc", "docx"), parsed.extensions)
        assertEquals("/pdf/doc/docx/", parsed.encodedExtensions)
        assertEquals(listOf("report"), parsed.includeTokens)
    }

    @Test
    fun parsesStrictAndInclusiveComparisonsInBinaryUnits() {
        assertEquals(10L * 1024 * 1024 + 1, SearchQueryParser.parse(">10m").minSizeBytes)
        assertEquals(100L * 1024, SearchQueryParser.parse(">=100k").minSizeBytes)
        assertEquals(1024L * 1024 * 1024 - 1, SearchQueryParser.parse("<1g").maxSizeBytes)
        assertEquals(500L, SearchQueryParser.parse("<=500b").maxSizeBytes)
        assertEquals(2L * 1024, SearchQueryParser.parse(">=2KB").minSizeBytes)
        assertEquals(3L * 1024 * 1024, SearchQueryParser.parse("<=3Mb").maxSizeBytes)
        assertEquals(4L * 1024 * 1024 * 1024, SearchQueryParser.parse(">=4GB").minSizeBytes)
    }

    @Test
    fun keepsTightestBoundsAndPreservesEmptyRanges() {
        val parsed = SearchQueryParser.parse(">1KB >=3k >=2k <4KB <=5k")
        assertEquals(3072L, parsed.minSizeBytes)
        assertEquals(4095L, parsed.maxSizeBytes)
        assertTrue(SearchQueryParser.parse(">1b <=1b").let { it.minSizeBytes!! > it.maxSizeBytes!! })
        assertEquals(-1L, SearchQueryParser.parse("<0b").maxSizeBytes)
        assertEquals(Long.MAX_VALUE, SearchQueryParser.parse(">=${Long.MAX_VALUE}b").minSizeBytes)
        val impossible = SearchQueryParser.parse(">${Long.MAX_VALUE}b")
        assertEquals(Long.MAX_VALUE, impossible.minSizeBytes)
        assertEquals(Long.MAX_VALUE - 1, impossible.maxSizeBytes)
    }

    @Test
    fun treatsIncompleteMalformedAndOverflowingSyntaxAsLiteralWords() {
        val input = "- > ext: <= ext:pdf/slash"
        assertEquals(ParsedSearchQuery(includeTokens = input.split(' ')), SearchQueryParser.parse(input))
        val overflow = ">999999999999999999999b <=${Long.MAX_VALUE}gb"
        val parsed = SearchQueryParser.parse(overflow)
        assertEquals(overflow.split(' '), parsed.includeTokens)
        assertNull(parsed.minSizeBytes)
        assertNull(parsed.maxSizeBytes)
        assertNull(SearchQueryParser.parse("").encodedExtensions)
    }
}

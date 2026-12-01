package com.findany.app.ui.screen

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import com.findany.app.data.search.SearchQueryParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchHighlightTest {
    @Test
    fun highlightsChineseAndCaseInsensitiveMatchesAtTheirOriginalPositions() {
        val style = SpanStyle(fontWeight = FontWeight.Bold)
        val name = "İ前端简历.PDF"
        val highlighted = highlightName(name, listOf("i", "简历", "pdf"), style)

        assertEquals(name, highlighted.text)
        assertEquals(listOf("İ", "简历", "PDF"), highlighted.spanStyles.map { name.substring(it.start, it.end) })
    }

    @Test
    fun mergesOverlappingMatches() {
        val name = "abababa.zip"
        val highlighted = highlightName(name, listOf("aba", "bab"), SpanStyle(fontWeight = FontWeight.Bold))

        assertEquals(1, highlighted.spanStyles.size)
        assertEquals(0, highlighted.spanStyles.single().start)
        assertEquals(7, highlighted.spanStyles.single().end)
    }

    @Test
    fun mapsPinyinMatchesBackToTheChineseCharacters() {
        val style = SpanStyle(fontWeight = FontWeight.Bold)
        val name = "2026前端简历.PDF"
        for (token in listOf("jl", "jianli")) {
            val highlighted = highlightName(name, listOf(token, "pdf"), style)
            assertEquals(listOf("简历", "PDF"), highlighted.spanStyles.map { name.substring(it.start, it.end) })
        }
        val partial = highlightName(name, listOf("anl"), style)
        assertEquals("简历", partial.spanStyles.single().let { name.substring(it.start, it.end) })
    }

    @Test
    fun highlightsOnlyPositiveTermsFromAnAdvancedQuery() {
        val parsed = SearchQueryParser.parse("JL -草稿 ext:pdf,docx >10m <=2g")
        val name = "简历草稿 ext:pdf,docx >10m <=2g.PDF"
        val highlighted = highlightName(name, parsed.includeTokens, SpanStyle(fontWeight = FontWeight.Bold))

        assertEquals(name, highlighted.text)
        assertEquals(listOf("简历"), highlighted.spanStyles.map { name.substring(it.start, it.end) })
    }

    @Test
    fun leavesFileNamesUnstyledWhenTheQueryOnlyContainsFilters() {
        val parsed = SearchQueryParser.parse("-pdf ext:pdf >=100k")
        val highlighted = highlightName("report.pdf", parsed.includeTokens, SpanStyle(fontWeight = FontWeight.Bold))

        assertTrue(highlighted.spanStyles.isEmpty())
    }
}

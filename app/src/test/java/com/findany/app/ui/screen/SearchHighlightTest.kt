package com.findany.app.ui.screen

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import org.junit.Assert.assertEquals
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
}

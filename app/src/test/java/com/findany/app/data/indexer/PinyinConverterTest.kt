package com.findany.app.data.indexer

import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test

class PinyinConverterTest {
    @Test
    fun transliteratesChineseWhilePreservingDigitsLatinAndPunctuation() {
        assertEquals(PinyinName("2026qianduanjianli.pdf", "2026qdjl.pdf"), PinyinConverter.convert("2026前端简历.PDF"))
        assertEquals(PinyinName("wechat-weixin.zip", "wechat-wx.zip"), PinyinConverter.convert("WeChat-微信.ZIP"))
        assertEquals(PinyinName("lvyou-😀.jpg", "ly-😀.jpg"), PinyinConverter.convert("旅游-😀.JPG"))
        assertEquals(PinyinName("", ""), PinyinConverter.convert("README.TXT"))
    }

    @Test
    fun coversEveryGb2312HanCharacter() {
        val gb2312 = Charset.forName("GB2312")
        var count = 0
        for (row in 0xB0..0xF7) {
            for (column in 0xA1..0xFE) {
                val char = String(byteArrayOf(row.toByte(), column.toByte()), gb2312).singleOrNull() ?: continue
                if (char == '\uFFFD') continue
                assertNotNull(char.toString(), PinyinConverter.syllable(char))
                count++
            }
        }
        assertEquals(6763, count)
    }
}

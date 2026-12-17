package com.trackferry.nativeapp.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsParserTest {

    @Test
    fun parsesWordByWordAndBilingualLyrics() {
        val mainLrc = """
            [00:02.00]<00:02.00>把<00:02.60>秘<00:03.20>密
            [00:07.20]它从来不回答
        """.trimIndent()
        val transLrc = """
            [00:02.00]Whisper secrets
            [00:07.20]It never replies
        """.trimIndent()

        val lines = LyricsParser.parse(mainLrc, transLrc)
        assertEquals(2, lines.size)
        assertEquals("把秘密", lines[0].text)
        assertEquals("Whisper secrets", lines[0].translation)
        assertEquals(3, lines[0].words.size)
        assertEquals(2_000L, lines[0].words[0].startMs)
        assertEquals(2_600L, lines[0].words[0].endMs)
        assertEquals("It never replies", lines[1].translation)
    }

    @Test
    fun findsActiveLineWithInterludeAndOffset() {
        val lines = LyricsParser.parse(
            """
            [00:05.00]第一句
            [00:12.00]第二句
            [00:20.00]第三句
            """.trimIndent()
        )
        assertEquals(-1, LyricsParser.findActiveLineIndex(lines, positionMs = 3_000L, offsetMs = 0L))
        assertEquals(0, LyricsParser.findActiveLineIndex(lines, positionMs = 5_500L, offsetMs = 0L))
        assertEquals(1, LyricsParser.findActiveLineIndex(lines, positionMs = 11_600L, offsetMs = 500L))
        assertEquals(0, LyricsParser.findActiveLineIndex(lines, positionMs = 12_200L, offsetMs = -500L))
        assertTrue(LyricsParser.lineProgress(lines[0], 8_500L, 0L) in 0.45f..0.55f)
    }
}

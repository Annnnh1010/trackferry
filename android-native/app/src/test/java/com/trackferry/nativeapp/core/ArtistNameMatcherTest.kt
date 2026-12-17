package com.trackferry.nativeapp.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtistNameMatcherTest {

    @Test
    fun splitsChorusAndDoesNotBreakEnglishWordsContainingFt() {
        assertEquals(listOf("周杰伦", "费玉清"), ArtistNameMatcher.splitArtistNames("周杰伦 / 费玉清"))
        assertEquals(listOf("甲", "乙", "丙", "丁"), ArtistNameMatcher.splitArtistNames("甲，乙；丙×丁"))
        assertEquals(listOf("A", "B", "C"), ArtistNameMatcher.splitArtistNames("A | B + C"))
        assertEquals(listOf("林俊杰", "蔡卓妍"), ArtistNameMatcher.splitArtistNames("林俊杰 feat. 蔡卓妍"))
        assertEquals(listOf("歌手甲", "歌手乙"), ArtistNameMatcher.splitArtistNames("歌手甲 vs. 歌手乙"))
        // 不能把 Taylor Swift / Daft Punk 中的 ft 误拆
        assertEquals(listOf("Taylor Swift"), ArtistNameMatcher.splitArtistNames("Taylor Swift"))
        assertEquals(listOf("Daft Punk"), ArtistNameMatcher.splitArtistNames("Daft Punk"))
    }

    @Test
    fun matchesTraditionalSimplifiedBracketsAndPunctuationLikeServer() {
        // 繁简归一（复用服务端 t2s.txt）
        assertTrue(ArtistNameMatcher.matches("陳奕迅", "陈奕迅"))
        assertTrue(ArtistNameMatcher.matches("周杰倫 / 費玉清", "周杰伦"))
        // 括号副名
        assertTrue(ArtistNameMatcher.matches("陈奕迅 (Eason Chan)", "陈奕迅"))
        assertTrue(ArtistNameMatcher.matches("陈奕迅 (Eason Chan)", "Eason Chan"))
        assertTrue(ArtistNameMatcher.matches("王菲 / 陈奕迅（Eason Chan）", "陈奕迅"))
        // 标点与全半角归一
        assertTrue(ArtistNameMatcher.matches("G.E.M. 邓紫棋", "GEM邓紫棋"))
        assertTrue(ArtistNameMatcher.matches("Ａ-Ｌｉｎ", "A.Lin"))
        assertFalse(ArtistNameMatcher.matches("Taylor Swift", "Taylor"))
    }
}

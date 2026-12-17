package com.trackferry.nativeapp.core

import org.junit.Assert.assertEquals
import org.junit.Test

class TitleOrderTest {
    @Test
    fun numbersGoBySizeAndCaseDoesNotMatter() {
        assertEquals(listOf("第1集", "第2集", "第10集"), TitleOrder.sorted(listOf("第10集", "第2集", "第1集")) { it })
        assertEquals(listOf("apple 2", "Banana", "cherry"), TitleOrder.sorted(listOf("cherry", "Banana", "apple 2")) { it })
        assertEquals(listOf("02 夜", "3 海", "10 风"), TitleOrder.sorted(listOf("10 风", "3 海", "02 夜")) { it })
    }
}

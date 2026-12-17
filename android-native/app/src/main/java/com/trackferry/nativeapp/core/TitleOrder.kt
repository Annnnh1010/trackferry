package com.trackferry.nativeapp.core

import java.text.Collator
import java.util.Locale

/**
 * 按标题排序，和服务端 `library.ByTitle` 一致：中文按拼音，数字按大小（“第2集”在“第10集”前），
 * 不分大小写；分不出先后的再比原文。
 */
object TitleOrder {
    private val digits = Regex("[0-9]+")

    private class Key(val title: String, val parts: List<Any>)

    fun <T> sorted(items: List<T>, title: (T) -> String): List<T> {
        val collator = Collator.getInstance(Locale.CHINA).apply { strength = Collator.SECONDARY }
        val order = Comparator<Key> { a, b -> compare(collator, a, b) }
        return items.map { it to keyOf(title(it)) }.sortedWith(compareBy(order) { it.second }).map { it.first }
    }

    /** 把标题拆成文字与数字相间的几段；数字去掉前导零，按位数和大小比。 */
    private fun keyOf(title: String): Key {
        val parts = mutableListOf<Any>()
        var from = 0
        for (m in digits.findAll(title)) {
            if (m.range.first > from) parts += title.substring(from, m.range.first)
            parts += m.value.toBigInteger()
            from = m.range.last + 1
        }
        if (from < title.length) parts += title.substring(from)
        return Key(title, parts)
    }

    private fun compare(collator: Collator, a: Key, b: Key): Int {
        for (i in 0 until minOf(a.parts.size, b.parts.size)) {
            val x = a.parts[i]
            val y = b.parts[i]
            val c = when {
                x is java.math.BigInteger && y is java.math.BigInteger -> x.compareTo(y)
                x is String && y is String -> collator.compare(x, y)
                x is java.math.BigInteger -> -1 // 数字排在文字前
                else -> 1
            }
            if (c != 0) return c
        }
        val c = a.parts.size.compareTo(b.parts.size)
        return if (c != 0) c else a.title.compareTo(b.title)
    }
}

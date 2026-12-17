package com.trackferry.nativeapp

import com.trackferry.nativeapp.ui.distinctKeys
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LazyKeysTest {
    @Test fun duplicatesGetSuffixAndFirstKeepsOriginal() {
        val keys = distinctKeys(listOf("晴天", "晴天", "七里香", "晴天")) { _, it -> it }
        assertEquals(listOf<Any>("晴天", "晴天#1", "七里香", "晴天#2"), keys)
    }

    @Test fun suffixNeverCollidesWithARealKey() {
        val keys = distinctKeys(listOf("a", "a#1", "a")) { _, it -> it }
        assertEquals(keys.size, keys.toSet().size)
    }

    // 防倒退：从数据里取 key 的列表必须走 keyedItems / keyedItemsIndexed，原生 items(key = …) 遇到重复数据会闪退。
    @Test fun noRawLazyItemsWithKey() {
        val offenders = mutableListOf<String>()
        val call = Regex("""(?<![\w.])(items|itemsIndexed)\(""")
        File("src/main/java").walkTopDown().filter { it.extension == "kt" && it.name != "LazyKeys.kt" }.forEach { file ->
            val text = file.readText()
            call.findAll(text).forEach { m ->
                var depth = 1
                var i = m.range.last + 1
                while (i < text.length && depth > 0) {
                    when (text[i]) { '(' -> depth++; ')' -> depth-- }
                    i++
                }
                val args = text.substring(m.range.last + 1, i - 1)
                if (Regex("""\bkey\s*=""").containsMatchIn(args)) {
                    offenders += "${file.name}:${text.substring(0, m.range.first).count { it == '\n' } + 1}"
                }
            }
        }
        assertTrue("这些列表用了原生 items(key = …)，改用 keyedItems / keyedItemsIndexed：$offenders", offenders.isEmpty())
    }
}

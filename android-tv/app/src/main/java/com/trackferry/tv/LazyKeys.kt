package com.trackferry.tv

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.runtime.Composable

// 懒加载列表的 key 一旦重复，Compose 会直接抛异常让应用闪退（预取时就会触发，一进页面就崩）。
// 服务端数据里同一首歌可能出现两次：歌单里加了两遍、播放队列重复、两个来源同名同歌手……
// 所以凡是从数据里取 key 的列表都走这里：保留原 key 让动画和滚动位置稳定，只给重复的那几条追加序号。

/** 把 [key] 算出的 key 去重：第一次出现的原样保留，之后重复的依次追加 `#1`、`#2`…… */
fun <T> distinctKeys(items: List<T>, key: (index: Int, item: T) -> Any): List<Any> {
    val used = HashSet<Any>(items.size * 2)
    return items.mapIndexed { index, item ->
        val base = key(index, item)
        if (used.add(base)) {
            base
        } else {
            var n = 1
            var next: Any = "$base#$n"
            while (!used.add(next)) {
                n++
                next = "$base#$n"
            }
            next
        }
    }
}

/** 等同 `items(items, key, contentType)`，但 key 重复时不会闪退。 */
fun <T> LazyListScope.keyedItems(
    items: List<T>,
    key: (item: T) -> Any,
    contentType: (item: T) -> Any? = { null },
    itemContent: @Composable LazyItemScope.(item: T) -> Unit,
) {
    val keys = distinctKeys(items) { _, item -> key(item) }
    items(count = items.size, key = { keys[it] }, contentType = { contentType(items[it]) }) {
        itemContent(items[it])
    }
}

/** 等同 `itemsIndexed(items, key, contentType)`，但 key 重复时不会闪退。 */
fun <T> LazyListScope.keyedItemsIndexed(
    items: List<T>,
    key: (index: Int, item: T) -> Any,
    contentType: (index: Int, item: T) -> Any? = { _, _ -> null },
    itemContent: @Composable LazyItemScope.(index: Int, item: T) -> Unit,
) {
    val keys = distinctKeys(items, key)
    items(count = items.size, key = { keys[it] }, contentType = { contentType(it, items[it]) }) {
        itemContent(it, items[it])
    }
}

/** 网格版：等同 `itemsIndexed(items, key, contentType)`，但 key 重复时不会闪退。 */
fun <T> LazyGridScope.keyedItemsIndexed(
    items: List<T>,
    key: (index: Int, item: T) -> Any,
    contentType: (index: Int, item: T) -> Any? = { _, _ -> null },
    itemContent: @Composable LazyGridItemScope.(index: Int, item: T) -> Unit,
) {
    val keys = distinctKeys(items, key)
    items(count = items.size, key = { keys[it] }, contentType = { contentType(it, items[it]) }) {
        itemContent(it, items[it])
    }
}

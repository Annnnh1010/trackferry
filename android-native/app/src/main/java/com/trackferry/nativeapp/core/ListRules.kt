// 由 design/generate_list_rules.py 从 design/list-rules.json 生成，不要手改。
package com.trackferry.nativeapp.core

object ListRules {
    /** 「接下来」一次显示多少首，点「更多」再加这么多 */
    const val PAGE = 60
    /** 「全部歌曲」一页多少首，各端一样 */
    const val LIBRARY_PAGE = 50
    /** 单曲开播时一次跟上多少首随机歌；之后按播放模式往下放，不再零碎续加 */
    const val FOLLOW = 500
    /** 把不在曲库里的一串在线歌推到音箱或电视时，从选中那首起最多带多少首 */
    const val PUSH_MOST = 200
    /** 一个播放列表最多多少首 */
    const val MAX_QUEUE = 20000
    /** 「接下来」先列当前之后的歌；只有列表循环时，才把当前之前的歌接在后面。随机放完一轮会重新打乱，所以不接。 */
    val WRAP_MODES: Set<String> = setOf("loop")

    /** 「接下来」按顺序列出的位置：count 首、正放第 pos 首、播放模式 mode。 */
    fun upcoming(count: Int, pos: Int, mode: String): List<Int> {
        if (count <= 0 || pos >= count) return emptyList()
        val out = ArrayList<Int>(count)
        for (i in maxOf(pos + 1, 0) until count) out.add(i)
        if (mode in WRAP_MODES) for (i in 0 until pos) out.add(i)
        return out
    }

    data class Case(val count: Int, val pos: Int, val mode: String, val want: List<Int>)

    /** 各端共用的核对用例，测试逐条跑过。 */
    val CASES: List<Case> = listOf(
        Case(0, 0, "loop", listOf()),
        Case(1, 0, "loop", listOf()),
        Case(5, 2, "loop", listOf(3, 4, 0, 1)),
        Case(5, 2, "shuffle", listOf(3, 4)),
        Case(5, 2, "one", listOf(3, 4)),
        Case(5, 2, "order", listOf(3, 4)),
        Case(5, 4, "loop", listOf(0, 1, 2, 3)),
        Case(5, 4, "order", listOf()),
        Case(3, -1, "loop", listOf(0, 1, 2)),
        Case(3, 7, "loop", listOf()),
    )
}

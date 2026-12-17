package com.trackferry.tv

/**
 * 合唱署名拆成一位位歌手，和网页（copy.ts 的 singers）、服务器（names.Artists）认同一套分隔：
 * / & 、 , ， ; ； | + × 以及 feat / ft / vs。
 */
private val Between = Regex("""\s*[/&、,，;；|+×]\s*|\s+(?:feat\.?|ft\.?|vs\.?)\s+""", RegexOption.IGNORE_CASE)
private val Placeholder = Regex("""^(downloads?|unknown( artist)?|music|track\s*\d*|未知(歌手|艺术家|艺人)?|佚名|下载)$""", RegexOption.IGNORE_CASE)

/** 一条署名里的歌手，各一次；文件夹名、「未知歌手」这类占位不算。 */
internal fun singers(credit: String?): List<String> {
    val out = mutableListOf<String>()
    for (part in credit.orEmpty().split(Between)) {
        val n = part.trim()
        if (n.isEmpty() || Placeholder.matches(n)) continue
        if (out.none { it.equals(n, ignoreCase = true) }) out += n
    }
    return out
}

/**
 * 在某位歌手（或某张专辑的歌手）自己的页面上，署名里去掉这一页的主人：
 * 合唱的读作「和 费玉清」，只有主人自己唱的就不再写。besides 为空时原样给出。
 */
internal fun creditBesides(credit: String, besides: String): String {
    if (besides.isBlank()) return credit
    val all = singers(credit)
    val own = singers(besides).map { it.lowercase() }
    val rest = all.filter { it.lowercase() !in own }
    return when {
        all.isEmpty() -> ""
        rest.size == all.size -> rest.joinToString(" / ")
        rest.isEmpty() -> ""
        else -> "和 " + rest.joinToString(" / ")
    }
}

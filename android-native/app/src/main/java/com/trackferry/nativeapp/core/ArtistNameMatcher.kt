package com.trackferry.nativeapp.core

/**
 * 与服务端 `internal/names/names.go` 对齐的歌手拆分与归一化规则：
 * - 分隔符：`/&、,，;；|+×` 与带空格边界的 `feat.` / `feat` / `ft.` / `ft` / `vs.` / `vs`（避免误切 Daft / Swift 等词）；
 * - 括号副名：`"陈奕迅 (Eason Chan)"` 同时产出原名、括号外主名与括号内副名；
 * - 归一化：全角转半角、仅保留字母与数字、转小写、繁转简（复用服务端同一张 `t2s.txt` 映射表）。
 */
object ArtistNameMatcher {

    private const val SPLIT_DELIMITERS = "/&、,，;；|+×"

    private val featSeparators = arrayOf(" feat.", " feat ", " ft.", " ft ", " vs. ", " vs ")

    private val t2sMap: Map<Int, Int> by lazy { loadT2sMap() }

    private fun loadT2sMap(): Map<Int, Int> {
        val stream = ArtistNameMatcher::class.java.classLoader?.getResourceAsStream("t2s.txt")
            ?: return emptyMap()
        val lines = stream.bufferedReader(Charsets.UTF_8).use { reader ->
            reader.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        }
        if (lines.size < 2) return emptyMap()
        val from = lines[0].codePoints().toArray()
        val to = lines[1].codePoints().toArray()
        val count = minOf(from.size, to.size)
        val map = HashMap<Int, Int>(count * 2)
        for (i in 0 until count) {
            map[from[i]] = to[i]
        }
        return map
    }

    /** 对应服务端 `names.Norm`：半角化、去标点空格、转小写、繁转简。 */
    fun norm(s: String): String {
        if (s.isEmpty()) return ""
        val sb = StringBuilder(s.length)
        val map = t2sMap
        var i = 0
        while (i < s.length) {
            var cp = s.codePointAt(i)
            i += Character.charCount(cp)
            // 全角 ASCII 转半角（与 golang.org/x/text/width.Narrow 对齐）
            if (cp in 0xFF01..0xFF5E) {
                cp -= 0xFEE0
            } else if (cp == 0x3000) {
                cp = 0x0020
            }
            if (!Character.isLetter(cp) && !Character.isDigit(cp)) continue
            cp = Character.toLowerCase(cp)
            val mapped = map[cp]
            if (mapped != null) cp = mapped
            sb.appendCodePoint(cp)
        }
        return sb.toString()
    }

    private fun closingBracket(c: Char): Char = when (c) {
        '(' -> ')'
        '（' -> '）'
        '[' -> ']'
        '【' -> '】'
        '《' -> '》'
        '「' -> '」'
        else -> '\u0000'
    }

    /** 对应服务端 `names.SplitTitle`：剥离括号内容与 ` - ` 后缀。 */
    fun splitTitle(s: String): Pair<String, String> {
        val p = StringBuilder(s.length)
        val e = StringBuilder()
        var close = '\u0000'
        for (ch in s) {
            when {
                close != '\u0000' -> {
                    if (ch == close) {
                        close = '\u0000'
                        e.append(' ')
                    } else {
                        e.append(ch)
                    }
                }
                closingBracket(ch) != '\u0000' && p.toString().isNotBlank() -> {
                    close = closingBracket(ch)
                }
                else -> p.append(ch)
            }
        }
        var plain = p.toString().trim()
        var extra = e.toString().trim()
        val dashIdx = plain.indexOf(" - ")
        if (dashIdx > 0) {
            val left = plain.substring(0, dashIdx).trim()
            if (left.isNotEmpty()) {
                val right = plain.substring(dashIdx + 3)
                plain = left
                extra = "$right $extra".trim()
            }
        }
        return plain to extra
    }

    private fun splitFeat(s: String): List<String> {
        val lower = s.lowercase()
        for (sep in featSeparators) {
            val idx = lower.indexOf(sep)
            if (idx > 0) {
                return listOf(s.substring(0, idx), s.substring(idx + sep.length))
            }
        }
        return listOf(s)
    }

    /** 对应服务端 `names.ArtistCredits`：拆出原始展示用的多位歌手名列表。 */
    fun splitArtistNames(raw: String): List<String> {
        if (raw.isBlank()) return emptyList()
        val out = ArrayList<String>(4)
        var start = 0
        for (i in 0..raw.length) {
            if (i == raw.length || SPLIT_DELIMITERS.indexOf(raw[i]) >= 0) {
                if (i > start) {
                    val part = raw.substring(start, i)
                    for (credit in splitFeat(part)) {
                        val trimmed = credit.trim()
                        if (trimmed.isNotEmpty() && trimmed !in out) {
                            out.add(trimmed)
                        }
                    }
                }
                start = i + 1
            }
        }
        return if (out.isEmpty()) listOf(raw.trim()) else out
    }

    /** 对应服务端 `names.Artists`：拆出归一化后的全部歌手键（含括号内外）。 */
    fun normalizedArtists(s: String): List<String> {
        if (s.isBlank()) return emptyList()
        val out = ArrayList<String>(4)
        for (credit in splitArtistNames(s)) {
            val n = norm(credit)
            if (n.isNotEmpty()) out.add(n)
            val (plain, extra) = splitTitle(credit)
            if (extra.isNotEmpty()) {
                val np = norm(plain)
                if (np.isNotEmpty()) out.add(np)
                val ne = norm(extra)
                if (ne.isNotEmpty()) out.add(ne)
            }
        }
        return out
    }

    /** 对应服务端 `names.ArtistMatch`（带预归一化目标，便于大曲库循环内零重复归一化）。 */
    fun matchesNormalized(credit: String, wantNorm: String): Boolean {
        if (wantNorm.isEmpty() || credit.isBlank()) return false
        if (norm(credit) == wantNorm) return true
        for (part in normalizedArtists(credit)) {
            if (part == wantNorm) return true
        }
        return false
    }

    /** 对应服务端 `names.ArtistMatch`：优先走 Rust `tf-core` 同源实现，纯 JVM 单测自动回退 Kotlin。 */
    fun matches(credit: String, want: String): Boolean {
        TfCoreBridge.artistMatch(credit, want)?.let { return it }
        return matchesNormalized(credit, norm(want))
    }
}

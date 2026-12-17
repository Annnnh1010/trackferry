package com.trackferry.nativeapp.core

import com.trackferry.nativeapp.model.LyricLine
import com.trackferry.nativeapp.model.LyricWord

/**
 * 解析标准 LRC 逐行歌词与增强型 `<mm:ss.xx>` 逐字歌词，并支持双语同行合并。
 */
object LyricsParser {
    private val lineTimestampRegex = Regex("""\[(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?]""")
    private val wordTimestampRegex = Regex("""<(\d{1,2}):(\d{2})(?:\.(\d{1,3}))?>([^<]+)""")
    private val offsetTagRegex = Regex("""\[offset\s*:\s*([+-]?\d+)\s*]""", RegexOption.IGNORE_CASE)
    private val metaTagRegex = Regex("""^\[[a-zA-Z]+:.*]$""")

    fun parse(lrcContent: String, translationLrc: String? = null): List<LyricLine> {
        if (lrcContent.isBlank()) return emptyList()
        TfCoreBridge.parseLyrics(lrcContent, translationLrc)?.let { return it }
        if (TfCoreBridge.isNativeAvailable) return emptyList()

        val lrcOffsetMs = offsetTagRegex.find(lrcContent)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: 0L

        val translationMap = mutableMapOf<Long, String>()
        if (!translationLrc.isNullOrBlank()) {
            val transOffsetMs = offsetTagRegex.find(translationLrc)?.groupValues?.getOrNull(1)?.toLongOrNull() ?: lrcOffsetMs
            parseRawLines(translationLrc, transOffsetMs).forEach { (timeMs, text, _) ->
                if (text.isNotBlank()) translationMap[timeMs] = text
            }
        }

        val rawLines = parseRawLines(lrcContent, lrcOffsetMs)
        if (rawLines.isEmpty()) {
            // 纯文本无时间戳歌词：不误判为纯音乐，按静态行完整展示
            val plainLines = lrcContent.lineSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() && !metaTagRegex.matches(it) }
                .toList()
            if (plainLines.isEmpty()) return emptyList()
            return plainLines.map { text ->
                LyricLine(startMs = -1L, endMs = -1L, text = text)
            }
        }

        val grouped = linkedMapOf<Long, MutableList<ParsedRaw>>()
        for (item in rawLines) {
            grouped.getOrPut(item.startMs) { mutableListOf() }.add(item)
        }

        val sortedTimes = grouped.keys.sorted()
        val result = ArrayList<LyricLine>(sortedTimes.size)
        for (i in sortedTimes.indices) {
            val startMs = sortedTimes[i]
            val entries = grouped[startMs].orEmpty()
            val primary = entries.first()
            val inlineTrans = entries.getOrNull(1)?.text
            val trans = translationMap[startMs] ?: inlineTrans
            val nextStart = sortedTimes.getOrNull(i + 1) ?: (startMs + 5_000L)
            val resolvedWords = resolveWordEndTimes(primary.words, nextStart)
            result.add(
                LyricLine(
                    startMs = startMs,
                    endMs = nextStart,
                    text = primary.text,
                    translation = trans,
                    words = resolvedWords,
                )
            )
        }
        return result
    }

    /**
     * 根据当前播放时间与歌词偏移量查找激活行索引；若在首句前间奏或纯文本无时间轴歌词返回 -1。
     */
    fun findActiveLineIndex(lines: List<LyricLine>, positionMs: Long, offsetMs: Long): Int {
        if (lines.isEmpty()) return -1
        if (lines.first().startMs < 0L) return -1
        val adjusted = positionMs + offsetMs
        if (adjusted < lines.first().startMs) return -1
        var low = 0
        var high = lines.lastIndex
        var answer = 0
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].startMs <= adjusted) {
                answer = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return answer
    }

    /** 检测当前是否处于前奏或曲中长间奏（下一句距当前句 ≥ 14s 且距离当前句已超过 6s）。 */
    fun isInterlude(lines: List<LyricLine>, activeIndex: Int, positionMs: Long, offsetMs: Long): Boolean {
        if (lines.isEmpty() || lines.first().startMs < 0L) return false
        val adjusted = positionMs + offsetMs
        if (activeIndex < 0) return adjusted < lines.first().startMs
        val cur = lines.getOrNull(activeIndex) ?: return false
        val next = lines.getOrNull(activeIndex + 1) ?: return false
        val gap = next.startMs - cur.startMs
        return gap >= 14_000L && (adjusted - cur.startMs) >= 6_000L && (next.startMs - adjusted) >= 2_000L
    }

    /**
     * 计算逐字歌词在当前行的进度（0f..1f）。
     */
    fun lineProgress(line: LyricLine, positionMs: Long, offsetMs: Long): Float {
        val adjusted = positionMs + offsetMs
        val span = (line.endMs - line.startMs).coerceAtLeast(1L)
        return ((adjusted - line.startMs).toFloat() / span.toFloat()).coerceIn(0f, 1f)
    }

    private data class ParsedRaw(
        val startMs: Long,
        val text: String,
        val words: List<LyricWord>,
    )

    private fun parseRawLines(raw: String, lrcOffsetMs: Long = 0L): List<ParsedRaw> {
        val output = mutableListOf<ParsedRaw>()
        raw.lineSequence().forEach { line ->
            val trimmed = line.trim()
            if (trimmed.isEmpty()) return@forEach
            val matches = lineTimestampRegex.findAll(trimmed).toList()
            if (matches.isEmpty()) return@forEach
            val bodyStart = matches.last().range.last + 1
            val body = trimmed.substring(bodyStart).trim()
            if (body.isEmpty()) return@forEach

            val words = parseWords(body, lrcOffsetMs)
            val plainText = if (words.isNotEmpty()) {
                words.joinToString(separator = "") { it.text }
            } else {
                body
            }

            for (m in matches) {
                // LRC 规范与 PWA 约定：[offset:+N] 表示歌词提前 N ms，因此时间戳需减去 lrcOffsetMs
                val ms = (toMillis(m.groupValues[1], m.groupValues[2], m.groupValues[3]) - lrcOffsetMs).coerceAtLeast(0L)
                output.add(ParsedRaw(ms, plainText, words))
            }
        }
        return output
    }

    private fun parseWords(body: String, lrcOffsetMs: Long = 0L): List<LyricWord> {
        val matches = wordTimestampRegex.findAll(body).toList()
        if (matches.isEmpty()) return emptyList()
        return matches.map { m ->
            val start = (toMillis(m.groupValues[1], m.groupValues[2], m.groupValues[3]) - lrcOffsetMs).coerceAtLeast(0L)
            LyricWord(startMs = start, endMs = start + 350L, text = m.groupValues[4])
        }
    }

    private fun resolveWordEndTimes(words: List<LyricWord>, lineEndMs: Long): List<LyricWord> {
        if (words.isEmpty()) return emptyList()
        return words.mapIndexed { idx, w ->
            val end = words.getOrNull(idx + 1)?.startMs ?: lineEndMs.coerceAtLeast(w.startMs + 250L)
            w.copy(endMs = end.coerceAtLeast(w.startMs + 80L))
        }
    }

    private fun toMillis(minStr: String, secStr: String, fracStr: String): Long {
        val min = minStr.toLongOrNull() ?: 0L
        val sec = secStr.toLongOrNull() ?: 0L
        val ms = when (fracStr.length) {
            0 -> 0L
            1 -> (fracStr.toLongOrNull() ?: 0L) * 100L
            2 -> (fracStr.toLongOrNull() ?: 0L) * 10L
            else -> fracStr.take(3).toLongOrNull() ?: 0L
        }
        return min * 60_000L + sec * 1_000L + ms
    }
}

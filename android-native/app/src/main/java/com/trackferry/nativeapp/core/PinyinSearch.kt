package com.trackferry.nativeapp.core

import com.trackferry.nativeapp.model.Track

/**
 * 轻量离线中文全文、全拼与首字母秒搜器（零外部大字典依赖，毫秒级响应）。
 */
object PinyinSearch {
    private val charPinyinMap: Map<Char, String> = mapOf(
        '树' to "shu", '洞' to "dong", '林' to "lin", '间' to "jian", '信' to "xin", '号' to "hao",
        '雨' to "yu", '后' to "hou", '蘑' to "mo", '菇' to "gu", '调' to "tiao", '频' to "pin",
        '九' to "jiu", '十' to "shi", '八' to "ba", '点' to "dian", '六' to "liu", '夜' to "ye",
        '渡' to "du", '星' to "xing", '河' to "he", '青' to "qing", '灯' to "deng", '港' to "gang",
        '潮' to "chao", '汐' to "xi", '回' to "hui", '声' to "sheng", '白' to "bai", '露' to "lu",
        '舟' to "zhou", '晚' to "wan", '风' to "feng", '邮' to "you", '局' to "ju", '月' to "yue",
        '色' to "se", '胶' to "jiao", '片' to "pian", '琥' to "hu", '珀' to "po", '光' to "guang",
        '年' to "nian", '雾' to "wu", '山' to "shan", '行' to "xing", '云' to "yun", '端' to "duan",
        '电' to "dian", '台' to "tai", '晨' to "chen", '海' to "hai", '屿' to "yu", '清' to "qing",
        '茶' to "cha", '纸' to "zhi", '船' to "chuan", '秋' to "qiu", '分' to "fen", '夏' to "xia",
        '至' to "zhi", '冬' to "dong", '雪' to "xue", '春' to "chun", '眠' to "mian", '落' to "luo",
        '日' to "ri", '飞' to "fei", '车' to "che", '长' to "chang", '街' to "jie", '微' to "wei",
        '蓝' to "lan", '橘' to "ju", '子' to "zi", '汽' to "qi", '水' to "shui", '深' to "shen",
        '潜' to "qian", '鲸' to "jing", '歌' to "ge", '南' to "nan", '岸' to "an", '北' to "bei",
        '风' to "feng", '留' to "liu", '声' to "sheng", '机' to "ji", '旧' to "jiu", '梦' to "meng",
        '游' to "you", '鱼' to "yu", '慢' to "man", '步' to "bu", '纯' to "chun", '音' to "yin",
        '乐' to "yue", '钢' to "gang", '琴' to "qin", '曲' to "qu", '空' to "kong", '谷' to "gu",
        '幽' to "you", '兰' to "lan", '岛' to "dao", '屿' to "yu", '来' to "lai", '客' to "ke",
        '无' to "wu", '名' to "ming", '之' to "zhi", '诗' to "shi", '星' to "xing", '尘' to "chen",
        '往' to "wang", '事' to "shi", '山' to "shan", '海' to "hai", '相' to "xiang", '逢' to "feng",
    )

    fun toFullPinyin(text: String): String {
        val sb = StringBuilder(text.length * 3)
        for (ch in text.lowercase()) {
            val py = charPinyinMap[ch]
            if (py != null) sb.append(py) else if (ch.isLetterOrDigit()) sb.append(ch)
        }
        return sb.toString()
    }

    fun toInitials(text: String): String {
        val sb = StringBuilder(text.length)
        for (ch in text.lowercase()) {
            val py = charPinyinMap[ch]
            if (py != null) sb.append(py[0]) else if (ch.isLetterOrDigit()) sb.append(ch)
        }
        return sb.toString()
    }

    fun matches(target: String, query: String): Boolean {
        val q = query.trim().lowercase()
        if (q.isEmpty()) return true
        val lower = target.lowercase()
        if (lower.contains(q)) return true
        val full = toFullPinyin(lower)
        if (full.contains(q)) return true
        val initials = toInitials(lower)
        return initials.contains(q)
    }

    fun searchTracks(tracks: List<Track>, query: String): List<Track> {
        val q = query.trim()
        if (q.isEmpty()) return tracks
        return tracks.filter { track ->
            matches(track.title, q) || matches(track.artist, q) || matches(track.album, q)
        }
    }
}

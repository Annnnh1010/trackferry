package com.trackferry.nativeapp.core

import com.trackferry.nativeapp.model.LibrarySnapshot
import org.json.JSONObject

/** 整个曲库的歌数。接上服务端后 [LibrarySnapshot.tracks] 只是第一页，不能拿它的长度当总数。 */
fun LibrarySnapshot.totalTracks(): Int = trackCount ?: tracks.size

/** 整个曲库的歌手数，同样不能用第一页的长度。 */
fun LibrarySnapshot.totalArtists(): Int = artistCount ?: artists.size

/**
 * 同时开着几个来源时，某个来源自己读进来的歌数（合并重复之前），和网页 songsIn/reportOf 一致。
 * 只开一个来源时返回 null：那时它的歌数就是整个曲库的歌数。
 */
fun sourceTracks(last: JSONObject?, kind: String): Int? {
    if (last?.optString("source") != "many") return null
    val report = if (kind == "files") last else {
        val parts = last.optJSONArray("parts") ?: return null
        (0 until parts.length()).firstNotNullOfOrNull { i ->
            parts.optJSONObject(i)?.takeIf { it.optString("source") == kind }
        } ?: return null
    }
    val roots = report.optJSONArray("roots") ?: return 0
    return (0 until roots.length()).sumOf { roots.optJSONObject(it)?.optInt("tracks", 0) ?: 0 }
}

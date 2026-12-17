package com.trackferry.nativeapp.network

import com.trackferry.nativeapp.model.ServerConfig
import org.json.JSONObject

internal fun JSONObject?.removedAwayUrls(): List<String> {
    val list = this?.optJSONArray("away_removed") ?: return emptyList()
    return (0 until list.length()).map { list.optString(it).trim().trimEnd('/') }.filter { it.isNotBlank() }
}

/**
 * 服务端下发地址后本机该存什么。
 * 服务端没有在外地址时保留用户自己填的，只有管理员删掉的那个才清；
 * 在家地址已有时不在这里换，要先确认新的连得上。
 */
internal fun mergeServerUrls(cfg: ServerConfig, homeUrl: String, awayUrl: String, awayRemoved: List<String>): ServerConfig {
    val home = homeUrl.trim().trimEnd('/')
    val away = awayUrl.trim().trimEnd('/')
    val keptAway = if (cfg.wanUrl.trimEnd('/') in awayRemoved) "" else cfg.wanUrl
    return cfg.copy(lanUrl = cfg.lanUrl.ifBlank { home }, wanUrl = away.ifBlank { keptAway })
}

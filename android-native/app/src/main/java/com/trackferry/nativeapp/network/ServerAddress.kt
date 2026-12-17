package com.trackferry.nativeapp.network

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** 把用户随手填的地址整理成可以依次尝试的完整网址。 */
object ServerAddress {
    const val DEFAULT_PORT = 18561

    /**
     * - 没写协议：局域网用 HTTP；公网先试 HTTPS，不通再试 HTTP；
     * - 局域网地址没写端口：先试默认端口 18561，再试原样；
     * - 粘贴了管理页的完整网址也行，查询与锚点会去掉。
     */
    fun candidates(input: String): List<String> {
        val raw = input.trim().substringBefore('#').substringBefore('?').trimEnd('/')
        if (raw.isBlank() || raw.any { it.isWhitespace() }) return emptyList()
        val hasScheme = raw.contains("://")
        val probe = (if (hasScheme) raw else "http://$raw").toHttpUrlOrNull() ?: return emptyList()
        val local = ServerGate.isLocalHost(probe.host)
        val full = when {
            hasScheme -> raw
            local -> "http://$raw"
            else -> "https://$raw"
        }.toHttpUrlOrNull() ?: return emptyList()

        val authority = raw.substringAfter("://").substringBefore('/')
        val hasPort = Regex(":\\d+$").containsMatchIn(authority.substringAfterLast(']'))
        val plain = full.toString().trimEnd('/')
        if (!hasScheme && !local) {
            val http = full.newBuilder().scheme("http").port(full.port.takeIf { hasPort } ?: 80).build()
            return listOf(plain, http.toString().trimEnd('/'))
        }
        if (hasPort || !local || full.isHttps) return listOf(plain)
        return listOf(full.newBuilder().port(DEFAULT_PORT).build().toString().trimEnd('/'), plain)
    }
}

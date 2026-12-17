package com.trackferry.app

import android.content.Context
import android.net.Uri
import androidx.core.content.edit

/**
 * 用户填过一次的服务器地址。整件事只有这一个设置，所以存在偏好里就够了。
 *
 * 存的是 base，例如 `http://10.10.1.18:18561`；网页永远是 `${base}/`。
 */
internal object Server {
    private const val PREFS = "trackferry"
    private const val KEY = "server"

    fun get(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.takeIf { it.isNotBlank() }

    fun set(context: Context, base: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putString(KEY, base) }
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { remove(KEY) }
    }

    /**
     * 把用户敲进来的东西理成一个 base：允许只填主机、允许带端口、允许已经粘了整条网址，
     * 也允许漏掉协议——一律补成 http，局域网里没有证书是常态。
     */
    fun normalize(raw: String): String? {
        var s = raw.trim()
        if (s.isEmpty()) return null
        if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
        val uri = runCatching { Uri.parse(s) }.getOrNull() ?: return null
        val host = uri.host ?: return null
        if (host.isBlank()) return null
        val port = if (uri.port > 0) ":${uri.port}" else ""
        val scheme = uri.scheme ?: "http"
        return "$scheme://$host$port"
    }

    fun page(base: String): Uri = Uri.parse(if (base.endsWith("/")) base else "$base/")
}

package com.trackferry.nativeapp.data

import android.content.Context
import com.trackferry.nativeapp.BuildConfig
import com.trackferry.nativeapp.design.ThemePreset
import com.trackferry.nativeapp.model.PerformanceTier
import com.trackferry.nativeapp.model.QualityTier
import com.trackferry.nativeapp.model.ServerConfig
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * 本地持久化配置：主题、服务器双地址与令牌、歌词偏移与译文开关、音质策略、EQ、性能档位。
 */
class AppPreferences(private val context: Context) {
    private val prefs = context.getSharedPreferences("trackferry_native_prefs", Context.MODE_PRIVATE)

    fun knowsExperience(server: String) = server.isNotBlank() && prefs.getBoolean("experience.$server", false)

    fun rememberExperience(server: String) {
        if (server.isNotBlank()) prefs.edit().putBoolean("experience.$server", true).apply()
    }

    fun loadThemePreset(): ThemePreset {
        val key = prefs.getString("theme_preset", ThemePreset.Night.key)
        return ThemePreset.entries.firstOrNull { it.key == key } ?: ThemePreset.Night
    }

    fun saveThemePreset(preset: ThemePreset) {
        prefs.edit().putString("theme_preset", preset.key).apply()
    }

    fun loadThemeMode(): String {
        val raw = prefs.getString("theme_mode", "system") ?: "system"
        return if (raw in setOf("system", "light", "dark")) raw else "system"
    }

    fun saveThemeMode(mode: String) {
        val clean = if (mode in setOf("system", "light", "dark")) mode else "system"
        prefs.edit().putString("theme_mode", clean).apply()
    }

    fun loadLightPreset(): ThemePreset {
        val key = prefs.getString("theme_light_preset", ThemePreset.Mist.key)
        val picked = ThemePreset.entries.firstOrNull { it.key == key && !it.isDark }
        return picked ?: ThemePreset.Mist
    }

    fun saveLightPreset(preset: ThemePreset) {
        if (!preset.isDark) {
            prefs.edit().putString("theme_light_preset", preset.key).apply()
        }
    }

    fun loadDarkPreset(): ThemePreset {
        val key = prefs.getString("theme_dark_preset", ThemePreset.Night.key)
        val picked = ThemePreset.entries.firstOrNull { it.key == key && it.isDark }
        return picked ?: ThemePreset.Night
    }

    fun saveDarkPreset(preset: ThemePreset) {
        if (preset.isDark) {
            prefs.edit().putString("theme_dark_preset", preset.key).apply()
        }
    }

    fun loadWebBitrate(): Int = prefs.getInt("web_bitrate", 0)

    fun saveWebBitrate(bitrate: Int) {
        prefs.edit().putInt("web_bitrate", bitrate).apply()
    }

    fun loadWebCodec(): String {
        val raw = prefs.getString("web_codec", "aac") ?: "aac"
        return if (raw == "mp3") "mp3" else "aac"
    }

    fun saveWebCodec(codec: String) {
        prefs.edit().putString("web_codec", if (codec == "mp3") "mp3" else "aac").apply()
    }

    fun loadPerformanceTier(defaultTier: PerformanceTier): PerformanceTier {
        val key = prefs.getString("perf_tier", null) ?: return defaultTier
        return PerformanceTier.entries.firstOrNull { it.key == key } ?: defaultTier
    }

    fun savePerformanceTier(tier: PerformanceTier) {
        prefs.edit().putString("perf_tier", tier.key).apply()
    }

    fun loadServerConfig(): ServerConfig {
        // 早期测试版把示例值当默认值写进了配置，读到就当没填。
        // 示例内网地址也可能正好是谁家的真地址，连上过真服务端（有真实 server_id）就保留
        val serverId = prefs.getString("server_id", "").orEmpty().takeUnless { it == "tf-sandbox-01" }.orEmpty()
        val lanUrl = prefs.getString("lan_url", "").orEmpty()
        return ServerConfig(
            lanUrl = if (serverId.isBlank() && lanUrl == "http://192.168.1.10:18561") "" else lanUrl,
            wanUrl = prefs.getString("wan_url", "").orEmpty().takeUnless { it == "https://music.example.com" }.orEmpty(),
            serverId = serverId,
            serverName = prefs.getString("server_name", "").orEmpty().takeUnless { it == "书房 NAS · TrackFerry" }.orEmpty(),
            deviceId = prefs.getString("device_id", "") ?: "",
            deviceToken = prefs.getString("device_token", "") ?: "",
            isSandboxMode = BuildConfig.DEBUG && prefs.getBoolean(KEY_DEMO, false),
            lanQuality = QualityTier.entries.firstOrNull { it.key == prefs.getString("lan_quality", "original") } ?: QualityTier.Original,
            wanQuality = QualityTier.entries.firstOrNull { it.key == prefs.getString("wan_quality", "320") } ?: QualityTier.High320,
            wifiOnlyLosslessDownload = prefs.getBoolean("wifi_only_dl", true),
            cacheLimitMb = prefs.getInt("cache_limit_mb", 4096),
        )
    }

    fun migrateLegacyServer(current: ServerConfig): ServerConfig? {
        if (prefs.getBoolean("legacy_server_imported", false)) return null
        val canImport = current.lanUrl.isBlank() && current.wanUrl.isBlank() && current.deviceToken.isBlank()
        val legacy = if (canImport) context.getSharedPreferences("trackferry", Context.MODE_PRIVATE)
            .getString("server", null)?.trim()?.toHttpUrlOrNull() else null
        val imported = legacy?.takeIf { it.username.isEmpty() && it.password.isEmpty() }?.let { url ->
            val address = url.newBuilder().encodedPath("/").query(null).fragment(null).build().toString().trimEnd('/')
            val wan = url.isHttps || !com.trackferry.nativeapp.network.ServerGate.isLocalHost(url.host)
            if (wan) current.copy(wanUrl = address) else current.copy(lanUrl = address)
        }
        if (imported != null) saveServerConfig(imported)
        prefs.edit().putBoolean("legacy_server_imported", true).apply()
        return imported
    }

    fun saveServerConfig(config: ServerConfig) {
        prefs.edit()
            .putString("lan_url", config.lanUrl)
            .putString("wan_url", config.wanUrl)
            .putString("server_id", config.serverId)
            .putString("server_name", config.serverName)
            .putString("device_id", config.deviceId)
            .putString("device_token", config.deviceToken)
            .remove("is_sandbox_mode")
            .putBoolean(KEY_DEMO, config.isSandboxMode)
            .putString("lan_quality", config.lanQuality.key)
            .putString("wan_quality", config.wanQuality.key)
            .putBoolean("wifi_only_dl", config.wifiOnlyLosslessDownload)
            .putInt("cache_limit_mb", config.cacheLimitMb)
            .apply()
    }

    fun loadEqPresetId(): String = prefs.getString("eq_preset_id", "flat") ?: "flat"

    fun saveEqPresetId(id: String) {
        prefs.edit().putString("eq_preset_id", id).apply()
    }

    fun loadEqEnabled(): Boolean = prefs.getBoolean("eq_enabled", true)

    fun loadEqBandGains(): List<Float>? {
        val raw = prefs.getString("eq_bands", null) ?: return null
        val parsed = raw.split(",").mapNotNull { it.trim().toFloatOrNull() }
        return parsed.takeIf { it.size == 10 }
    }

    fun loadEqPreampDb(): Float = prefs.getFloat("eq_preamp_db", 0f).coerceIn(-12f, 6f)

    fun loadEqAutoPreamp(): Boolean = prefs.getBoolean("eq_auto_preamp", true)

    fun loadEqBassBoost(): Float = prefs.getFloat("eq_bass_boost", 0f).coerceIn(0f, 1f)

    fun loadEqStereoWidth(): Float = prefs.getFloat("eq_stereo_width", 0f).coerceIn(0f, 1f)

    fun loadEqBalance(): Float = prefs.getFloat("eq_balance", 0f).coerceIn(-1f, 1f)

    fun saveEqProfile(
        enabled: Boolean,
        presetId: String,
        bandGains: List<Float>,
        preampDb: Float,
        autoPreamp: Boolean,
        bassBoost: Float,
        stereoWidth: Float,
        balance: Float,
    ) {
        prefs.edit()
            .putBoolean("eq_enabled", enabled)
            .putString("eq_preset_id", presetId)
            .putString("eq_bands", bandGains.joinToString(",") { "%.1f".format(it) })
            .putFloat("eq_preamp_db", preampDb.coerceIn(-12f, 6f))
            .putBoolean("eq_auto_preamp", autoPreamp)
            .putFloat("eq_bass_boost", bassBoost.coerceIn(0f, 1f))
            .putFloat("eq_stereo_width", stereoWidth.coerceIn(0f, 1f))
            .putFloat("eq_balance", balance.coerceIn(-1f, 1f))
            .apply()
    }

    fun loadLyricOffsetMs(): Long = prefs.getLong("lyric_offset_ms", 0L).coerceIn(-60_000L, 60_000L)

    fun saveLyricOffsetMs(offsetMs: Long) {
        prefs.edit().putLong("lyric_offset_ms", offsetMs.coerceIn(-60_000L, 60_000L)).apply()
    }

    fun loadShowTranslation(): Boolean = prefs.getBoolean("show_translation", true)

    fun saveShowTranslation(show: Boolean) {
        prefs.edit().putBoolean("show_translation", show).apply()
    }

    fun loadWifiOnlyLossless(): Boolean = prefs.getBoolean("wifi_only_dl", true)

    fun saveWifiOnlyLossless(enabled: Boolean) {
        prefs.edit().putBoolean("wifi_only_dl", enabled).apply()
    }

    fun loadLyricFontSize(): String = prefs.getString("lyric_font_size", "Medium") ?: "Medium"

    fun saveLyricFontSize(name: String) {
        prefs.edit().putString("lyric_font_size", name).apply()
    }

    private fun historyKey(owner: String) = if (owner.isEmpty()) "search_history" else "search_history.$owner"

    fun loadSearchHistory(owner: String = ""): List<String> {
        val raw = prefs.getString(historyKey(owner), "").orEmpty()
        if (raw.isBlank()) return emptyList()
        // 去重：历史条目在搜索页里直接当列表 key，重复会闪退
        return raw.split("\u001F").map { it.trim() }.filter { it.isNotBlank() }.distinct().take(12)
    }

    fun saveSearchHistory(items: List<String>, owner: String = "") {
        prefs.edit().putString(historyKey(owner), items.take(12).joinToString("\u001F")).apply()
    }

    fun loadRecentSentTracks(): List<com.trackferry.nativeapp.model.Track> {
        val raw = prefs.getString("search_sent_tracks", "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id").ifBlank { continue }
                    val title = o.optString("title").ifBlank { continue }
                    val artist = o.optString("artist")
                    val album = o.optString("album")
                    add(
                        com.trackferry.nativeapp.model.Track(
                            id = id,
                            title = title,
                            artist = artist,
                            artistId = o.optString("artist_id"),
                            album = album,
                            albumId = o.optString("album_id"),
                            durationMs = o.optLong("duration_ms", 180_000L).coerceAtLeast(1_000L),
                            coverUrl = o.optString("cover_url").ifBlank { null },
                            artwork = com.trackferry.nativeapp.network.ClientApiService.paletteForSeed("$id-$album-$title"),
                            streamUrl = o.optString("stream_url").ifBlank { null },
                            sourcePlatform = o.optString("source_platform", "曲库"),
                            sourceKey = o.optString("source_key", "library"),
                        ),
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveRecentSentTracks(tracks: List<com.trackferry.nativeapp.model.Track>) {
        val arr = org.json.JSONArray()
        tracks.take(12).forEach { t ->
            arr.put(
                org.json.JSONObject()
                    .put("id", t.id)
                    .put("title", t.title)
                    .put("artist", t.artist)
                    .put("artist_id", t.artistId)
                    .put("album", t.album)
                    .put("album_id", t.albumId)
                    .put("duration_ms", t.durationMs)
                    .put("cover_url", t.coverUrl.orEmpty())
                    .put("stream_url", t.streamUrl.orEmpty())
                    .put("source_platform", t.sourcePlatform)
                    .put("source_key", t.sourceKey),
            )
        }
        prefs.edit().putString("search_sent_tracks", arr.toString()).apply()
    }

    private companion object {
        /** 旧键 `is_sandbox_mode` 默认是开，升级后不能沿用，否则又会自动进演示数据。 */
        const val KEY_DEMO = "demo_mode"
    }
}

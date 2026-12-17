package com.trackferry.nativeapp.core

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONArray
import org.json.JSONObject

/**
 * 全局在线音源与 Subsonic 服务器元信息表（1:1 对齐 `web/src/route.ts` 的 `learnSources` / `stopLabel` / `originLabels`）。
 *
 * - 从 `/api/library`、`/api/sources`、`/api/sources/subsonic` 学习每台 `subsonic-<id>` 的真实名称、软件品牌与自选角标；
 * - 统一提供上游来源分类校验（`resolveOrigin`）、展示名称（`sourceDisplayName`）与悬停说明（`sourceTooltip`）；
 * - `revision` 在音源开关变更时递增，驱动搜索页自动刷新在线结果（对齐网页端 `sources.turn++`）。
 */
data class SourceMeta(
    val source: String,
    val label: String = "",
    val brand: String = "",
    val badge: String = "",
    val enabled: Boolean = true,
)

data class SourceCatalogState(
    val entries: Map<String, SourceMeta> = emptyMap(),
    val revision: Int = 0,
)

object SourceCatalog {
    private val builtInLabels: Map<String, String> = mapOf(
        "library" to "曲库",
        "kuwo" to "酷我",
        "kugou" to "酷狗",
        "migu" to "咪咕",
        "netease" to "网易云",
        "xiaomi" to "小爱",
        "feiniu" to "飞牛音乐",
        "folder" to "音乐文件夹",
        "navidrome" to "Navidrome",
        "jellyfin" to "Jellyfin",
        "emby" to "Emby",
    )

    /** 来源分类的标准展示名称（1:1 对齐 `web/src/route.ts` 的 `originLabels`）。 */
    val originLabels: Map<String, String> = mapOf(
        "qq" to "QQ 音乐",
        "qishui" to "汽水音乐",
        "netease" to "网易云",
        "kuwo" to "酷我",
        "kugou" to "酷狗",
        "migu" to "咪咕",
        "bili" to "哔哩哔哩",
        "ytm" to "YouTube Music",
        "apple" to "Apple Music",
        "deezer" to "Deezer",
        "qianqian" to "千千音乐",
        "xiami" to "虾米",
    )

    private val _state = MutableStateFlow(SourceCatalogState())
    val state: StateFlow<SourceCatalogState> = _state.asStateFlow()

    fun isServer(source: String?): Boolean = !source.isNullOrBlank() && source.trim().lowercase().startsWith("subsonic-")

    /** 从 `online` 键值推导来源键（如 `subsonic-abc:tx_1` → `subsonic-abc`，`name:...` 返回空）。 */
    fun onlineFrom(key: String?, source: String? = null): String {
        val explicit = source?.trim().orEmpty()
        if (explicit.isNotBlank()) return explicit
        val raw = key?.trim()?.removePrefix("online:").orEmpty()
        val idx = raw.indexOf(':')
        if (idx <= 0) return ""
        val head = raw.substring(0, idx).trim()
        return if (head.equals("name", ignoreCase = true)) "" else head
    }

    /** 校验后端下发的标准来源分类标识；遵守不透明 ID 契约，不拆解条目键值。 */
    fun resolveOrigin(origin: String?): String? {
        val k = origin?.trim()?.lowercase().orEmpty()
        if (k.isEmpty()) return null
        val known = TfCoreBridge.clientPolicy("origin") { put("origin", k) } as? Boolean ?: (k in originLabels)
        return k.takeIf { known }
    }

    fun brandOf(source: String?, snapshot: SourceCatalogState = _state.value): String? {
        val k = source?.trim()?.lowercase().orEmpty()
        if (k.isEmpty()) return null
        return snapshot.entries[k]?.brand?.takeIf { it.isNotBlank() }
    }

    fun badgeOf(source: String?, snapshot: SourceCatalogState = _state.value): String? {
        val k = source?.trim()?.lowercase().orEmpty()
        if (k.isEmpty()) return null
        return snapshot.entries[k]?.badge?.takeIf { it.isNotBlank() }
    }

    /** 返回音源/服务器本身名称（对应网页 `stopLabel[source]`）。 */
    fun stopLabel(source: String?, snapshot: SourceCatalogState = _state.value): String {
        val k = source?.trim()?.lowercase().orEmpty()
        if (k.isEmpty()) return ""
        builtInLabels[k]?.let { return it }
        snapshot.entries[k]?.label?.takeIf { it.isNotBlank() }?.let { return it }
        return if (isServer(k)) "我的服务器" else originLabels[k] ?: source?.trim().orEmpty()
    }

    /** 优先展示上游来源分类名称（如 QQ 音乐、汽水音乐），否则回退为音源或服务器名称。 */
    fun sourceDisplayName(
        source: String?,
        origin: String? = null,
        snapshot: SourceCatalogState = _state.value,
    ): String {
        val key = source?.trim().orEmpty()
        (TfCoreBridge.clientPolicy("source") {
            put("source", key)
            put("origin", origin)
            put("label", snapshot.entries[key.lowercase()]?.label)
        } as? String)?.let { return it }
        val up = resolveOrigin(origin)
        if (up != null) {
            originLabels[up]?.let { return it }
        }
        return stopLabel(key, snapshot)
    }

    /** 说明文案：同时指明来源分类与所经由的服务器。 */
    fun sourceTooltip(
        source: String?,
        origin: String? = null,
        snapshot: SourceCatalogState = _state.value,
    ): String {
        val up = resolveOrigin(origin)
        if (up != null && originLabels[up] != null && isServer(source)) {
            return "${originLabels[up]}（经 ${stopLabel(source, snapshot)}）"
        }
        val label = sourceDisplayName(source, origin, snapshot)
        return if (label.isNotBlank()) "来源：$label" else ""
    }

    /** 从 `/api/library` 或 `/api/sources` 返回的 `sources` 数组学习音源元信息。 */
    fun learnFromSourcesJson(arr: JSONArray?, whole: Boolean = false) {
        if (arr == null) return
        val incoming = buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val key = obj.optString("source").ifBlank { obj.optString("name") }.trim().lowercase()
                if (key.isBlank()) continue
                add(
                    SourceMeta(
                        source = key,
                        label = obj.optString("label").trim(),
                        brand = obj.optString("brand").trim().lowercase(),
                        badge = if (obj.has("badge")) obj.optString("badge").trim() else "",
                        enabled = obj.optBoolean("enabled", true),
                    ),
                )
            }
        }
        learnSources(incoming, whole = whole)
    }

    /** 从 `/api/sources/subsonic` 返回的 `servers` 数组学习 Subsonic 服务器名称、品牌与角标。 */
    fun learnFromSubsonicJson(arr: JSONArray?, whole: Boolean = true) {
        if (arr == null) return
        val incoming = buildList(arr.length()) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val id = obj.optString("id").trim()
                val source = obj.optString("source").trim().lowercase().ifBlank {
                    if (id.isNotBlank()) "subsonic-$id" else ""
                }
                if (source.isBlank()) continue
                val health: JSONObject? = obj.optJSONObject("health")
                val brand = obj.optString("brand")
                    .ifBlank { obj.optString("type") }
                    .ifBlank { health?.optString("brand").orEmpty() }
                    .trim()
                    .lowercase()
                add(
                    SourceMeta(
                        source = source,
                        label = obj.optString("name").ifBlank { health?.optString("label").orEmpty() }.trim(),
                        brand = brand,
                        badge = obj.optString("badge").ifBlank { health?.optString("badge").orEmpty() }.trim(),
                        enabled = health?.optBoolean("enabled", true) ?: obj.optBoolean("enabled", true),
                    ),
                )
            }
        }
        learnSources(incoming, whole = whole)
    }

    fun learnSources(list: List<SourceMeta>, whole: Boolean = false) {
        _state.update { cur ->
            val next = cur.entries.toMutableMap()
            var changed = false
            if (whole) {
                val kept = list.mapTo(HashSet()) { it.source.lowercase() }
                val toRemove = next.keys.filter { isServer(it) && it !in kept }
                toRemove.forEach {
                    next.remove(it)
                    changed = true
                }
            }
            for (item in list) {
                val key = item.source.trim().lowercase()
                if (key.isEmpty()) continue
                val prev = next[key]
                val merged = SourceMeta(
                    source = key,
                    label = item.label.ifBlank { prev?.label.orEmpty() },
                    brand = item.brand.ifBlank { prev?.brand.orEmpty() },
                    badge = if (item.badge.isNotEmpty() || whole) item.badge else prev?.badge.orEmpty(),
                    enabled = item.enabled,
                )
                if (merged != prev) {
                    next[key] = merged
                    changed = true
                }
            }
            if (changed) cur.copy(entries = next) else cur
        }
    }

    /** 音源开关变化时通知在线搜索失效并重新拉取。 */
    fun notifySourcesChanged(sourceKey: String? = null, enabled: Boolean? = null) {
        _state.update { cur ->
            val nextEntries = if (!sourceKey.isNullOrBlank() && enabled != null) {
                val k = sourceKey.trim().lowercase()
                val prev = cur.entries[k] ?: SourceMeta(source = k)
                cur.entries + (k to prev.copy(enabled = enabled))
            } else {
                cur.entries
            }
            cur.copy(entries = nextEntries, revision = cur.revision + 1)
        }
    }

    internal fun resetForTest() {
        _state.value = SourceCatalogState()
    }
}

package com.trackferry.tv

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

private const val API = "api/tv/v1"
internal const val MEDIA_ORIGIN = "https://trackferry.invalid/$API/audio"
internal data class Server(val address: HttpUrl, val name: String, val pin: String, val web: Boolean = false)
internal data class TvLink(
    val server: Server,
    val token: String,
    val alternate: Server? = null,
    val homeKbps: Int = 0,
    val awayKbps: Int = 320,
) {
    /** 当前生效的取流码率（0 为原文件；在家默认原文件，在外默认 320k）。 */
    val activeKbps: Int get() = if (server.web) awayKbps else homeKbps
    val hasBothRoutes: Boolean get() = alternate != null && alternate.address != server.address
}
internal data class TvNetworkInfo(val homeUrl: String, val awayUrl: String, val awayRemoved: List<String> = emptyList(), val tvPort: Int = 18562)

/**
 * 按服务端下发的地址算出第二个地址。服务端没有时保留原来的，只有管理员删掉的那个才去掉。
 * 在家地址换成电视直连接口：主机用服务端的，端口用服务端报的；接口没开就不动。
 */
internal fun TvLink.nextAlternate(info: TvNetworkInfo): Server? {
    if (server.web) {
        val host = info.homeUrl.toHttpUrlOrNull()?.host ?: return alternate
        if (info.tvPort !in 1..65535 || alternate?.web == false && alternate.address.host == host) return alternate
        return Server(HttpUrl.Builder().scheme("https").host(host).port(info.tvPort).build(), server.name, server.pin)
    }
    val away = info.awayUrl.takeIf { it.startsWith("https://", ignoreCase = true) }?.let(::serverAddress)
    if (away != null) return Server(away, server.name, server.pin, web = true)
    return alternate?.takeUnless { it.web && it.address.toString().trimEnd('/') in info.awayRemoved }
}
internal data class PairAttempt(val server: Server, val id: String, val seed: String, val token: String) {
    val code get() = pairCode(server.pin, id, seed, sha256(token))
}
internal data class NasTrack(val id: Long, val title: String, val artist: String, val album: String, val albumId: String, val duration: Long,
                             val cover: String = "", val online: String = "", val source: String = "", val restricted: Boolean = false, val note: String = "", val dead: String = "",
                             val origin: String = "", val byName: Boolean = false)
internal data class ListeningQueue(val tracks: List<NasTrack>, val playlist: String = "", val title: String = "", val ordered: Boolean = false,
                                   val resumeIndex: Int = -1, val resumePosition: Long = 0)
/** 全部歌曲的一页，与网页同一份服务端分页。 */
internal data class TrackCatalog(val items: List<NasTrack>, val page: Int, val pages: Int, val total: Int)
internal data class SearchResults(val tracks: List<NasTrack>, val unavailable: List<String> = emptyList())
internal data class Collection(val title: String, val source: String, val id: String = "", val name: String = "", val artist: String = "", val cover: String = "", val count: Int = 0,
                                 val local: Boolean = false, val readOnly: Boolean = false)
internal data class Shelf(val picks: List<NasTrack>, val collections: List<Collection>)
/** 在线搜到的一张专辑或一位歌手：和网页一样当只读歌单打开、放，编号是「album:酷我:1287」这样的。 */
internal data class OnlineShelf(val kind: String, val id: String, val source: String, val name: String, val artist: String,
                                val cover: String, val songs: Int, val albums: Int, val released: Long, val origin: String = "") {
    val list get() = "$kind:$source:$id"
    val collection get() = Collection(name, "playlist", list, artist = if (kind == "album") artist else "", cover = cover, count = songs)
}
/** 一页在线专辑或歌手，more 是后面还有。 */
internal data class OnlinePage(val items: List<OnlineShelf>, val total: Int, val more: Boolean, val page: Int)
/** What a song really plays as: "FLAC 16bit 44.1kHz", "MP3 128k". */
internal data class TvTech(
    val label: String,
    val tier: String,
    val known: Boolean,
    val origin: String = "",
    val originName: String = "",
    val brand: String = "",
    val upstream: String = "",
    val source: String = "",
) {
    val shown get() = when (tier) { "hires" -> "高解析 $label"; "lossless" -> "无损 $label"; else -> label }
}
/** 榜单：一个平台（网易云、酷我、酷狗、QQ 音乐）和它的几张榜。plays 为 false 的（QQ）放不了自己的歌，按歌名去别处找。 */
internal data class ChartPlatform(val key: String, val name: String, val plays: Boolean, val charts: List<ChartRef>)
internal data class ChartRef(val key: String, val title: String)
/** 榜上的一首：曲库有的带 track，在线能放的带 key，都没有就是放不了。 */
internal data class ChartEntry(val rank: Int, val title: String, val artist: String, val album: String, val duration: Long, val state: String,
                               val track: NasTrack?, val cover: String, val key: String, val source: String, val byName: Boolean, val origin: String = "") {
    /** 放给电视自己的那一首；放不了的是 null。 */
    val playable: NasTrack? get() = track ?: if (state == "online" && key.isNotBlank())
        NasTrack(0, title, artist, album, "", duration, cover = cover, online = key, source = source, origin = origin, byName = byName) else null
}
internal data class ChartPage(val entries: List<ChartEntry>, val total: Int, val library: Int, val online: Int, val synced: Long)
/** 一首在线歌的预载情况；source、origin 是实际用的那一份，别家或服务器代放时才有。 */
internal data class TvPrep(val state: String, val why: String, val source: String, val origin: String)
internal data class TvVersion(val track: NasTrack, val tech: TvTech, val error: String)
internal data class TrackLyrics(val lines: List<LyricLine>, val offset: Long)
/** 一台可以跟随的设备：kind 是 speaker 或 tv，state 是 playing、paused、idle、offline；at 是收到它的时刻。 */
internal data class FollowDevice(val id: String, val name: String, val kind: String, val state: String, val song: NasTrack?,
                                 val position: Long, val duration: Long, val at: Long = android.os.SystemClock.elapsedRealtime()) {
    val playing get() = state == "playing"
    val sounding get() = song != null && (state == "playing" || state == "paused")
}
internal fun followDevice(o: JSONObject) = FollowDevice(o.optString("id"), o.optString("name").ifBlank { "未命名设备" }, o.optString("kind"), o.optString("state"),
    o.optJSONObject("song")?.let { NasTrack(it.optLong("id"), it.optString("title"), it.optString("artist"), it.optString("album"), it.optString("album_id"),
        it.optLong("duration_ms"), it.optString("cover"), it.optString("online"), it.optString("source"),
        origin = it.optString("origin"), byName = it.optBoolean("by_name")) }?.takeIf { it.title.isNotBlank() },
    o.optLong("position_ms").coerceAtLeast(0), o.optLong("duration_ms").coerceAtLeast(0))
internal class TvHttpError(val status: Int, message: String) : IOException(message)
private const val MAX_APP = 80L shl 20

/** The app of the server's version, as the server has it ready (see internal/update/tv.go). */
internal data class TvApp(val version: String, val abi: String, val phase: String, val done: Long, val total: Long, val size: Long, val sha256: String, val error: String) {
    companion object {
        fun of(o: JSONObject) = TvApp(o.optString("version"), o.optString("abi"), o.optString("phase"), o.optLong("done"), o.optLong("total"),
            o.optLong("size"), o.optString("sha256"), o.optString("error"))
    }
}

private val random = SecureRandom()
private fun ByteArray.hex() = joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
private fun sha256(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)
private fun sha256(s: String) = sha256(s.toByteArray(Charsets.UTF_8)).hex()
internal fun pairCode(pin: String, id: String, seed: String, tokenHash: String): String {
    val bytes = sha256("TrackFerry TV v1\n$pin\n$id\n$seed\n$tokenHash".toByteArray())
    return BigInteger(1, bytes.copyOf(8)).mod(BigInteger.valueOf(1_000_000)).toString().padStart(6, '0')
}

// Only an unauthenticated info probe can learn a key. All subsequent requests use an exact SPKI pin.
private class ServerTrust(private val expected: String?) : X509TrustManager {
    @Volatile var observed: String? = null
        private set

    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) { throw CertificateException("Unexpected client certificate") }
    override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) {
        val leaf = chain?.firstOrNull() ?: throw CertificateException("Server key missing")
        leaf.checkValidity()
        val actual = sha256(leaf.publicKey.encoded).hex()
        if (expected != null && expected != actual) throw CertificateException("TrackFerry identity changed")
        observed = actual
    }
}

private fun client(trust: ServerTrust?): OkHttpClient {
    val builder = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(4, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS)
    if (trust == null) return builder.build()
    val tls = SSLContext.getInstance("TLS")
    tls.init(null, arrayOf(trust), random)
    return builder.sslSocketFactory(tls.socketFactory, trust)
        .hostnameVerifier { _, _ -> trust.observed != null }
        .build()
}

private fun Server.transport() = client(if (web) null else ServerTrust(pin))

internal fun serverAddress(raw: String): HttpUrl? {
    val entered = raw.trim()
    if (entered.isEmpty()) return null
    val explicit = "://" in entered
    val url = (if (explicit) entered else "https://$entered").toHttpUrlOrNull() ?: return null
    if (!url.isHttps || url.username.isNotEmpty() || url.password.isNotEmpty() || url.query != null || url.fragment != null) return null
    if (!explicit && url.encodedPath != "/") return null
    val hasPort = entered.substringBefore('/').substringAfterLast(']').contains(':')
    return if (!explicit && !hasPort) url.newBuilder().port(18562).build() else url
}

internal object TvClient {
    fun probe(address: HttpUrl, expected: String? = null, web: Boolean = false): Server {
        require(address.isHttps)
        val trust = if (web) null else ServerTrust(expected)
        val probe = client(trust)
        try {
            val info = get(probe, address, "info", null)
            val pin = info.getString("id")
            if (!pin.matches(Regex("[0-9a-f]{64}")) || info.optInt("protocol") != 1 ||
                expected != null && pin != expected || !web && trust?.observed != pin ||
                web != info.optBoolean("web")) throw IOException("服务身份或版本不匹配")
            return Server(address, info.getString("name"), pin, web)
        } finally { probe.connectionPool.evictAll() }
    }

    fun begin(server: Server, name: String): PairAttempt {
        val seed = ByteArray(32).also(random::nextBytes).hex()
        val token = ByteArray(32).also(random::nextBytes).hex()
        val http = server.transport()
        try {
            val body = JSONObject().put("name", name).put("commitment", sha256(seed)).put("token_hash", sha256(token))
            val id = post(http, server.address, "pair", body).getString("id")
            if (!id.matches(Regex("[0-9a-f]{32}"))) throw IOException("配对请求无效")
            val attempt = PairAttempt(server, id, seed, token)
            status(http, attempt) // makes this code visible to the authenticated approval endpoint
            return attempt
        } finally { http.connectionPool.evictAll() }
    }

    fun awaitApproval(attempt: PairAttempt): Boolean {
        val http = attempt.server.transport()
        try { return status(http, attempt) == "approved" }
        finally { http.connectionPool.evictAll() }
    }

    fun cancel(attempt: PairAttempt) {
        val http = attempt.server.transport()
        try { post(http, attempt.server.address, "pair/cancel", proof(attempt)) }
        finally { http.connectionPool.evictAll() }
    }

    private fun proof(attempt: PairAttempt): JSONObject = JSONObject().put("id", attempt.id).put("seed", attempt.seed)

    private fun status(http: OkHttpClient, attempt: PairAttempt): String = post(http, attempt.server.address, "pair/status",
        proof(attempt)).getString("status")

    private fun post(http: OkHttpClient, address: HttpUrl, path: String, request: JSONObject): JSONObject =
        json(http, Request.Builder().url(address.newBuilder().addPathSegments("$API/$path").build())
            .post(request.toString().toRequestBody("application/json".toMediaType())).build())

    internal fun get(http: OkHttpClient, address: HttpUrl, path: String, token: String?, query: List<Pair<String, String>> = emptyList()): JSONObject {
        val url = address.newBuilder().addPathSegments("$API/$path")
        for ((k, v) in query) url.addQueryParameter(k, v)
        val req = Request.Builder().url(url.build())
        if (token != null) req.header("Authorization", "Bearer $token")
        return json(http, req.build())
    }

    internal fun json(http: OkHttpClient, request: Request): JSONObject = http.newCall(request).execute().use { response ->
        val body = response.body ?: throw IOException("服务器没有返回数据")
        if (!response.isSuccessful) {
            val detail = runCatching { JSONObject(response.peekBody(8192).string()).optString("message") }.getOrNull()
            throw TvHttpError(response.code, detail?.takeIf { it.isNotBlank() } ?: "服务器暂不可用（${response.code}）")
        }
        val content = response.peekBody(32L * 1024 * 1024 + 1)
        if (content.contentLength() > 32L * 1024 * 1024) throw IOException("曲库响应过大")
        JSONObject(content.string())
    }
}

internal class NasConnection(val link: TvLink) {
    private val art = object : LruCache<String, Bitmap>(18 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val http = link.server.transport()
    private fun get(path: String, vararg query: Pair<String, String>) = TvClient.get(http, link.server.address, path, link.token, query.toList())
    fun shelf(batch: Long): Shelf {
        val result = get("shelf", "batch" to batch.toString())
        val lists = mutableListOf(Collection("我喜欢的音乐", "favorites", count = result.optInt("favorite_count")))
        result.optJSONArray("albums").objects().forEach { lists += Collection(it.getString("name"), "album", it.getString("id"), artist = it.optString("artist"), cover = it.optString("cover"), count = it.optInt("tracks")) }
        result.optJSONArray("artists").objects().forEach { lists += Collection(it.getString("name"), "artist", name = it.getString("name"), cover = it.optString("cover"), count = it.optInt("tracks")) }
        val playlists = try { playlists() }
        catch (e: TvHttpError) { if (e.status == 502) emptyList() else throw e }
        lists += playlists
        return Shelf(result.optJSONArray("picks").tracks(), lists)
    }
    fun search(q: String, online: Boolean = false): SearchResults {
        if (!online) return SearchResults(get("search", "q" to q).optJSONArray("tracks").tracks())
        val result = get("online", "q" to q)
        sourceLabels()
        val tracks = result.optJSONArray("songs").objects().map {
            NasTrack(0, it.getString("title"), it.optString("artist"), it.optString("album"), "", it.optLong("duration_ms"),
                cover = it.optString("cover"), online = it.getString("key"), source = it.optString("source"), restricted = it.optBoolean("restricted") || it.optString("dead").isNotEmpty(), note = it.optString("note"), dead = it.optString("dead"),
                origin = it.optString("origin"))
        }
        val unavailable = result.optJSONArray("sources").objects()
            .filter { it.optString("state") in setOf("error", "timeout", "open") }
            .map { it.getString("source") }.distinct()
        return SearchResults(tracks, unavailable)
    }
    /** 在线的专辑（kind = "album"）或歌手（"artist"），一页 20 个，与网页搜索页同一份。 */
    fun onlineShelves(kind: String, q: String, page: Int = 1): OnlinePage {
        val r = get("online/${kind}s", "q" to q, "page" to page.toString())
        return OnlinePage(r.optJSONArray("items").objects().map {
            OnlineShelf(it.optString("kind", kind), it.getString("id"), it.getString("source"), it.optString("name"), it.optString("artist"),
                it.optString("cover"), it.optInt("songs"), it.optInt("albums"), it.optLong("released_ms"), it.optString("origin"))
        }, r.optInt("total"), r.optBoolean("more"), r.optInt("page", page))
    }
    fun charts() = get("charts").optJSONArray("platforms").objects().map { p ->
        ChartPlatform(p.getString("key"), p.optString("name"), p.optBoolean("plays", true),
            p.optJSONArray("charts").objects().map { ChartRef(it.getString("key"), it.optString("title")) })
    }
    /** 一个平台的每张榜里曲库有几首。 */
    fun chartCounts(platform: String): Map<String, Int> = get("charts/$platform").optJSONArray("charts").objects()
        .filter { it.optString("error").isEmpty() }
        .associate { it.getString("key") to (it.optJSONObject("summary")?.optInt("library") ?: 0) }
    fun chart(platform: String, key: String): ChartPage {
        val r = get("charts/$platform/$key")
        val s = r.optJSONObject("summary") ?: JSONObject()
        val entries = r.optJSONArray("entries").objects().mapIndexed { i, e ->
            ChartEntry(i + 1, e.optString("title"), e.optString("artist"), e.optString("album"), e.optLong("duration_ms"), e.optString("state"),
                e.optJSONObject("track")?.let { JSONArray().put(it) }.tracks().firstOrNull(),
                e.optString("cover"), e.optString("key"), e.optString("source"), e.optBoolean("by_name"), e.optString("origin"))
        }
        return ChartPage(entries, s.optInt("total", entries.size), s.optInt("library"), s.optInt("online"), r.optLong("synced_ms"))
    }
    /** 把榜单现在的样子存成歌单，回名字和存了几首。 */
    fun saveChart(platform: String, key: String): Pair<String, Int> {
        val r = post("charts/$platform/$key/save", JSONObject().put("name", ""))
        return (r.optJSONObject("list")?.optString("name").orEmpty()) to r.optInt("added")
    }
    /** 全部歌曲的一页（50 首）：sort 为 name 按歌名，否则按收录时间从新到旧。 */
    fun allTracks(page: Int, sort: String): TrackCatalog = get("tracks", "page" to page.toString(), "sort" to sort).let {
        TrackCatalog(it.optJSONArray("items").tracks(), it.optInt("page", page), it.optInt("pages", 1).coerceAtLeast(1), it.optInt("total"))
    }
    fun playlists() = get("playlists", "source" to "all").optJSONArray("playlists").objects().map {
        Collection(it.getString("name"), "playlist", it.getString("guid"), artist = it.optString("from"),
            cover = it.optString("coverId").takeUnless { value -> value == "null" }.orEmpty(), count = it.optInt("trackCount"),
            local = it.optBoolean("local"), readOnly = it.optBoolean("read_only"))
    }
    /** 在线歌在不在收藏里。 */
    fun onlineFavorite(key: String) = get("online/favorite", "key" to key).optBoolean("favorite")
    /** 收藏或取消收藏一首在线歌，回收藏后的状态和各个位置的结果。 */
    fun setOnlineFavorite(key: String, on: Boolean): Pair<Boolean, List<WriteTarget>> {
        val r = write("PUT", "online/favorite", JSONObject().put("key", key).put("on", on))
        return r.optBoolean("favorite") to r.optJSONArray("targets").objects().map(::writeTarget)
    }
    /**
     * 把一首歌加进一张或几张歌单，和网页同一份：曲库的歌给 id，在线歌给 key；
     * 在线歌加进飞牛等曲库服务器的歌单时，服务器先转存再加，那一处回 queued。
     */
    fun writePlaylists(ids: List<String>, song: SongRef): List<WriteTarget> {
        val body = JSONObject().put("ids", JSONArray(ids)).put("song", song.json())
        return slowPost("lists/playlist-writes", body).optJSONArray("targets").objects().map(::writeTarget)
    }
    /** 转存的概况：能不能转存、最近的任务各到哪一步。 */
    fun acquire() = TvAcquire.of(get("acquire"))
    /** 把一首在线歌加进转存队列，回这首的任务和新的概况。 */
    fun enqueueAcquire(track: NasTrack): Pair<TvAcquireTask?, TvAcquire> {
        val song = JSONObject().put("title", track.title).put("artist", track.artist).put("album", track.album)
        if (track.online.isNotBlank() && !track.byName) song.put("key", track.online)
        val r = post("acquire/tasks", JSONObject().put("songs", JSONArray().put(song)))
        return r.optJSONArray("tasks").objects().firstOrNull()?.let(TvAcquireTask::of) to TvAcquire.of(r.optJSONObject("overview") ?: JSONObject())
    }
    fun favorite(id: Long) = get("tracks/$id/favorite").getBoolean("favorite")
    fun setFavorite(id: Long, on: Boolean) = write("PUT", "tracks/$id/favorite", JSONObject().put("on", on)).getBoolean("favorite")
    fun addToPlaylist(guid: String, id: Long): Boolean {
        val path = link.server.address.newBuilder().addPathSegments("$API/playlists").addPathSegment(guid).addPathSegment("tracks").build()
        return write("POST", path, JSONObject().put("track_id", id)).getBoolean("changed")
    }
    private fun write(method: String, path: String, data: JSONObject) =
        write(method, link.server.address.newBuilder().addPathSegments("$API/$path").build(), data)
    private fun write(method: String, url: HttpUrl, data: JSONObject): JSONObject = TvClient.json(http, Request.Builder()
        .url(url).header("Authorization", "Bearer ${link.token}")
        .method(method, data.toString().toRequestBody("application/json".toMediaType())).build())
    private fun post(path: String, data: JSONObject): JSONObject = write("POST", path, data)
    /** 写歌单这类服务器要多等一会儿的：读超时放到 35 秒。 */
    private val patient by lazy { http.newBuilder().readTimeout(35, TimeUnit.SECONDS).build() }
    private fun slowPost(path: String, data: JSONObject): JSONObject = TvClient.json(patient, Request.Builder()
        .url(link.server.address.newBuilder().addPathSegments("$API/$path").build()).header("Authorization", "Bearer ${link.token}")
        .post(data.toString().toRequestBody("application/json".toMediaType())).build())
    fun sync(data: JSONObject) = post("sync",data)
    fun resolve(refs: JSONArray) = post("resolve",JSONObject().put("items",refs)).optJSONArray("tracks").tracks()
    fun pending(id: String) = get("pending", "command" to id).optBoolean("pending")
    fun queue(item: Collection) = listeningQueue(item).tracks
    fun listeningQueue(item: Collection): ListeningQueue {
        val data = get("queue", "source" to item.source, "id" to item.id, "name" to item.name)
        val tracks = data.optJSONArray("tracks").tracks()
        val rules = data.optJSONObject("listening")
        val resume = data.optJSONObject("resume")
        val selected = resume?.let { saved -> tracks.indexOfFirst { track ->
            if (track.id > 0) track.id == saved.optLong("track_id") else track.online == saved.optString("online")
        } } ?: -1
        return ListeningQueue(tracks, data.optString("playlist_id").takeIf { rules?.optBoolean("remember") == true }.orEmpty(),
            data.optString("name"), rules?.optBoolean("ordered") == true, selected, resume?.optLong("position_ms") ?: 0)
    }
    /** Songs to go on with after one put on alone, as the browser does. */
    fun drift() = get("queue", "source" to "random").optJSONArray("tracks").tracks()
    /** Keeps this song's lyric offset on the server, for every end alike. */
    fun setLyricsOffset(id: Long, ms: Long) = write("PUT", "lyrics/$id/offset", JSONObject().put("offset_ms", ms)).optLong("offset_ms")
    fun appStatus(abi: String) = TvApp.of(get("app", "abi" to abi))
    fun prepareApp(abi: String) = TvApp.of(write("POST", link.server.address.newBuilder().addPathSegments("$API/app")
        .addQueryParameter("abi", abi).build(), JSONObject()))
    /**
     * Fetches the app the server checked and checks it once more here: the sum must be the one the
     * server read from the signed release, or the file is thrown away.
     */
    fun downloadApp(abi: String, into: java.io.File, expected: String, progress: (Long, Long) -> Unit) {
        val url = link.server.address.newBuilder().addPathSegments("$API/app/apk").addQueryParameter("abi", abi).build()
        val slow = http.newBuilder().readTimeout(60, TimeUnit.SECONDS).build()
        slow.newCall(Request.Builder().url(url).header("Authorization", "Bearer ${link.token}").build()).execute().use { response ->
            if (!response.isSuccessful) throw TvHttpError(response.code, runCatching { JSONObject(response.peekBody(8192).string()).optString("message") }
                .getOrNull()?.takeIf { it.isNotBlank() } ?: "取不到新版应用（${response.code}）")
            val sum = response.header("X-TrackFerry-SHA256").orEmpty()
            if (sum != expected || !sum.matches(Regex("[0-9a-f]{64}"))) throw IOException("新版应用的校验值不对")
            val body = response.body ?: throw IOException("服务器没有返回数据")
            val total = body.contentLength()
            if (total > MAX_APP) throw IOException("新版应用过大")
            val digest = MessageDigest.getInstance("SHA-256")
            var done = 0L
            into.outputStream().use { out ->
                body.byteStream().use { input ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        done += n
                        if (done > MAX_APP) throw IOException("新版应用过大")
                        digest.update(buffer, 0, n)
                        out.write(buffer, 0, n)
                        progress(done, total)
                    }
                }
            }
            if (digest.digest().hex() != expected) { into.delete(); throw IOException("新版应用下载不完整，请重试") }
        }
    }
    fun tech(ref: String): TvTech = (if (ref.toLongOrNull() != null) get("tech", "track" to ref) else get("tech", "online" to ref)).tech()
    fun versions(title: String, artist: String, fresh: Boolean = false): List<TvVersion> {
        sourceLabels()
        return get("versions", *listOfNotNull("title" to title, "artist" to artist, if (fresh) "fresh" to "1" else null).toTypedArray()).optJSONArray("versions").objects().map {
            TvVersion(NasTrack(it.optLong("track_id"), it.optString("title"), it.optString("artist"), it.optString("album"), "", it.optLong("duration_ms"),
                it.optString("cover"), it.optString("online"), it.optString("source"), origin = it.optString("origin")), it.optJSONObject("tech")?.tech() ?: TvTech("", "", false), it.optString("error"))
        }
    }
    fun lyrics(id: Long): TrackLyrics {
        val response = get("lyrics/$id")
        return TrackLyrics(readLyrics(response.optString("lyrics")), response.optLong("offset_ms"))
    }
    /** 歌曲热评的一页，按点赞排；online 是在线歌的 key，曲库的歌只给歌名和歌手。 */
    fun comments(title: String, artist: String, online: String?, offset: Int = 0) = TvComments.of(get("comments",
        *listOfNotNull("title" to title, "artist" to artist, online?.let { "online" to it }, "tab" to "hot", "offset" to offset.toString()).toTypedArray()))
    /** Lyrics a platform has for an online song; its offset is kept on this screen only. */
    /** 播放队列里在线歌的预载情况：已备好、在准备、放不了，以及实际用哪一份。 */
    fun prepared(songs: List<Triple<String, String, String>>): Map<String, TvPrep> {
        val list = JSONArray()
        songs.forEach { (key, title, artist) -> list.put(JSONObject().put("key", key).put("title", title).put("artist", artist)) }
        val o = post("online-prepared", JSONObject().put("songs", list))
        return o.keys().asSequence().associateWith { k ->
            val p = o.getJSONObject(k)
            val v = p.optJSONObject("as")
            TvPrep(p.optString("state"), p.optString("why"), v?.optString("source").orEmpty(), v?.optString("origin").orEmpty())
        }
    }
    fun onlineLyrics(key: String) = TrackLyrics(readLyrics(get("online-lyrics", "key" to key).optString("lyrics")), 0)
    /** 能跟随的音箱和电视，在放的排前面（#57）。 */
    fun follows(): List<FollowDevice> = get("follow").optJSONArray("devices").objects().map(::followDevice)
    /** 一台设备此刻在放什么、放到哪；它已不在时是 404。 */
    fun follow(id: String): FollowDevice {
        val url = link.server.address.newBuilder().addPathSegments("$API/follow").addPathSegment(id).build()
        // 服务器给的是它答话那一刻的进度，大约在一来一回的正中；按正中算，网络慢时歌词也不落后
        val sent = android.os.SystemClock.elapsedRealtime()
        val o = TvClient.json(http, Request.Builder().url(url).header("Authorization", "Bearer ${link.token}").build())
        val back = android.os.SystemClock.elapsedRealtime()
        return followDevice(o).copy(at = (sent + back) / 2)
    }
    fun artwork(id: String, large: Boolean): Bitmap? {
        // A platform's cover is named by its address, so its id runs long; a server's
        // (Navidrome、Jellyfin、Emby) carries its prefix, "nd:" and the like.
        if (!id.matches(Regex("[A-Za-z0-9_:.-]{1,700}"))) return null
        val size = if (large) 600 else 160
        val url = link.server.address.newBuilder().addPathSegments("$API/cover").addPathSegment(id)
            .addQueryParameter("size", size.toString()).build()
        return image(url, "$id/$size", size)
    }

    /**
     * 自己没有封面的歌：问服务器要它的那一张，和网页同一个答案（曲库里同一首的、找过的、
     * 平台上同一首的）。quick 只查已有的，列表里用，不让服务器为一页歌跑去平台。
     */
    /** 自己加的音乐服务器（Subsonic 等）的名字；内置平台不在这里。读不到时下次再问。 */
    fun sourceLabels(): Map<String, String> {
        val now = System.currentTimeMillis()
        labels?.let { if (now - labelsAt < 10 * 60_000) return it }
        if (now - labelsAt < 30_000) return labels.orEmpty()
        labelsAt = now
        return try {
            val all = get("sources").optJSONArray("sources").objects()
            // 每台服务器的软件和自选角标，来源图标的右下角照着画
            tvServers = all.filter { it.optString("source").startsWith("subsonic-") }
                .associate { it.getString("source") to TvServerMark(it.optString("brand").lowercase(), it.optString("badge")) }
            all.filter { it.optString("label").isNotBlank() }
                .associate { it.getString("source") to it.getString("label") }
                .also { labels = it; tvLabels = it }
        } catch (e: Exception) { labels.orEmpty() }
    }
    @Volatile private var labels: Map<String, String>? = null
    @Volatile private var labelsAt = 0L
    fun findArtwork(title: String, artist: String, album: String, large: Boolean, quick: Boolean): Bitmap? {
        if (title.isBlank() || artist.isBlank()) return null
        val size = if (large) 600 else 160
        val key = "find/$title/$artist/$album/$size/$quick"
        missed[key]?.let { if (System.currentTimeMillis() - it < 5 * 60_000) return null }
        val url = link.server.address.newBuilder().addPathSegments("$API/cover/find")
            .addQueryParameter("title", title).addQueryParameter("artist", artist)
            .apply { if (album.isNotBlank()) addQueryParameter("album", album); if (quick) addQueryParameter("quick", "1") }
            .addQueryParameter("size", size.toString()).build()
        return image(url, key, size).also {
            if (it != null) return@also
            // 记太多就把过期的丢掉，还多就全清，别让它一直涨
            if (missed.size >= 500) {
                val now = System.currentTimeMillis()
                missed.entries.removeIf { e -> now - e.value >= 5 * 60_000 }
                if (missed.size >= 500) missed.clear()
            }
            missed[key] = System.currentTimeMillis()
        }
    }
    /** 刚问过、服务器说没有的，过一会儿再问。 */
    private val missed = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun image(url: HttpUrl, key: String, size: Int): Bitmap? {
        art.get(key)?.let { return it }
        val req = Request.Builder().url(url).header("Authorization", "Bearer ${link.token}").build()
        return http.newCall(req).execute().use { response ->
            if (!response.isSuccessful) return@use null
            val cap = 2L * 1024 * 1024
            val body = response.peekBody(cap + 1)
            if (body.contentLength() > cap) return@use null
            val data = body.bytes()
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(data, 0, data.size, bounds)
            val side = maxOf(bounds.outWidth, bounds.outHeight)
            if (side !in 1..8192) return@use null
            val opts = BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit((side / size).coerceAtLeast(1)) }
            BitmapFactory.decodeByteArray(data, 0, data.size, opts)?.also { art.put(key, it) }
        }
    }

    /** 从服务端拉取最新的在家/在外地址，供电视自动保存第二个地址（无需重新配对）。 */
    fun network(): TvNetworkInfo {
        val r = get("network")
        val removed = r.optJSONArray("away_removed")
        return TvNetworkInfo(
            homeUrl = r.optString("home_url", "").trim().trimEnd('/'),
            awayUrl = r.optString("away_url", "").trim().trimEnd('/'),
            awayRemoved = if (removed == null) emptyList() else List(removed.length()) { removed.optString(it).trim().trimEnd('/') },
            tvPort = r.optInt("tv_port", 18562),
        )
    }

    fun audio(request: Request): Call {
        val url = link.server.address.newBuilder().addPathSegments("$API/audio")
        for (key in listOf("track","online","title","artist")) request.url.queryParameter(key)?.let { url.addQueryParameter(key,it) }
        val lockedParam = request.url.queryParameter("kbps")?.toIntOrNull()
        val kbps = lockedParam ?: link.activeKbps
        if (kbps > 0 && request.url.queryParameter("track") != null && request.url.queryParameter("online") == null) {
            url.addQueryParameter("kbps", kbps.toString())
        }
        return http.newCall(request.newBuilder().url(url.build()).header("Authorization", "Bearer ${link.token}").build())
    }
}

private fun JSONObject.tech() = TvTech(
    label = optString("label"),
    tier = optString("tier"),
    known = optBoolean("known"),
    origin = optString("origin"),
    originName = optString("origin_name"),
    brand = optString("brand"),
    upstream = optString("upstream"),
    source = optString("source"),
)
internal fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else List(length(), ::getJSONObject)
private fun JSONArray?.tracks() = objects().map {
    NasTrack(it.getLong("id"), it.getString("title"), it.optString("artist"), it.optString("album"), it.optString("album_id"), it.optLong("duration_ms"), it.optString("cover"), it.optString("online"),
        source = it.optString("source"), origin = it.optString("origin"), byName = it.optBoolean("by_name"))
}

/** 要收藏、加歌单的一首：曲库的歌按 id，在线歌按 key。 */
internal data class SongRef(val track: Long = 0, val key: String = "", val title: String = "", val artist: String = "", val album: String = "") {
    val online get() = track <= 0
    fun json(): JSONObject = if (track > 0) JSONObject().put("track_id", track)
        else JSONObject().put("key", key).put("title", title).put("artist", artist).apply { if (album.isNotBlank()) put("album", album) }
    companion object {
        fun of(t: NasTrack) = SongRef(t.id.takeIf { it > 0 } ?: 0, if (t.id > 0) "" else t.online, t.title, t.artist, t.album)
    }
}
/** 收藏或歌单的一处写入结果：changed、unchanged、queued（先转存再加）、skipped、failed。 */
internal data class WriteTarget(val id: String, val name: String, val status: String, val message: String) {
    val ok get() = status == "changed" || status == "unchanged" || status == "queued"
}
private fun writeTarget(o: JSONObject) = WriteTarget(o.optString("id"), o.optString("name"), o.optString("status"), o.optString("message"))
/** 一首转存任务。 */
internal data class TvAcquireTask(val id: String, val key: String, val title: String, val artist: String, val status: String, val message: String, val trackId: Long) {
    val active get() = status in setOf("queued", "downloading", "tagging", "scanning")
    val label get() = when (status) {
        "queued" -> "排队中"; "downloading" -> "转存中"; "tagging" -> "整理信息"; "scanning" -> "同步曲库"
        "done" -> "已入库"; "existed" -> "曲库已有"; "failed" -> "没下成"; else -> status
    }
    companion object {
        fun of(o: JSONObject) = TvAcquireTask(o.optString("id"), o.optString("key"), o.optString("title"), o.optString("artist"),
            o.optString("status"), o.optString("message"), o.optLong("track_id"))
    }
}
/** 转存的概况。ready 是能下；autoPlaylist 是在线歌可以加进曲库服务器的歌单。 */
internal data class TvAcquire(val on: Boolean, val ready: Boolean, val autoPlaylist: Boolean, val error: String, val tasks: List<TvAcquireTask>, val via: String = "") {
    companion object {
        fun of(o: JSONObject) = TvAcquire(o.optBoolean("on"), o.optBoolean("ready"), o.optBoolean("auto_playlist"), o.optString("error"),
            o.optJSONArray("tasks").objects().map(TvAcquireTask::of), o.optString("via"))
    }
}

internal object NasPlayback {
    @Volatile var connection: NasConnection? = null
    @Volatile var visible = false
    val revoked = MutableStateFlow(false)
    val remoteSelection = MutableStateFlow<String?>(null)
    val relocated = MutableStateFlow<NasConnection?>(null)
    val calls = Call.Factory { request ->
        if (request.url.host != "trackferry.invalid" || request.url.encodedPath != "/$API/audio") throw IOException("不支持的音频地址")
        (connection ?: throw IOException("电视尚未连接曲库")).audio(request)
    }
}

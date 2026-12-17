package com.trackferry.nativeapp.core

import org.json.JSONArray
import org.json.JSONObject
import android.util.Log
import java.nio.ByteBuffer
import com.trackferry.nativeapp.model.LyricLine
import com.trackferry.nativeapp.model.LyricWord

/**
 * Rust `tf-core` 原生 JNI 桥接边界（1:1 对齐 `native-core/crates/tf-core/src/jni_bridge.rs`）。
 *
 * - 真机/模拟器打包了 `libtf_core.so` 时自动走 Rust 原生加速（同源 `internal/names/t2s.txt`、
 *   bundled SQLite + FTS5 曲库镜像与索引查询、拼音/简繁秒搜、强类型协议校验）；
 * - 本地纯 JVM 单元测试环境未加载 `.so` 时平滑回退到 Kotlin 实现，保证零崩溃可测试。
 */
object TfCoreBridge {
    @Volatile
    private var nativeLoaded: Boolean = false

    init {
        nativeLoaded = try {
            val testLibrary = System.getProperty("trackferry.test.nativeLibrary")
                ?.takeIf { System.getProperty("java.vm.name") != "Dalvik" }
            // 单元测试：同一个库文件在一个进程里只能被一个类加载器加载，而 Robolectric 每种配置各用一个类加载器，
            // 所以每次加载一份临时副本，各测试类互不占用
            if (testLibrary == null) System.loadLibrary("tf_core")
            else System.load(java.io.File.createTempFile("tf_core", ".lib").also { copy ->
                copy.deleteOnExit()
                java.io.File(testLibrary).copyTo(copy, overwrite = true)
            }.absolutePath)
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    val isNativeAvailable: Boolean get() = nativeLoaded
    val hasCompatiblePolicyContract: Boolean
        get() = (clientPolicy("contract") {} as? Number)?.toInt() == 4 && guarded("dsp_contract") {
            val handle = nativeDspOpen(48000, 2)
            if (handle == 0L) return@guarded false
            try {
                nativeDspProcess(handle, ByteBuffer.allocateDirect(4), 4, null, FloatArray(7))
            } finally {
                nativeDspClose(handle)
            }
        } == true
    internal val isJvmTest: Boolean
        get() = System.getProperty("java.vm.name") != "Dalvik" &&
            System.getProperty("trackferry.test.jvm") == "true"

    private inline fun <T> guarded(operation: String, call: () -> T): T? {
        if (!nativeLoaded) return null
        return try {
            call()
        } catch (error: LinkageError) {
            Log.e("TfCore", "$operation: ${error.javaClass.simpleName}")
            null
        } catch (error: Exception) {
            Log.e("TfCore", "$operation: ${error.javaClass.simpleName}")
            null
        }
    }

    internal fun verifyRelease(version: String, platform: String, sha256: String, signature: String): Boolean =
        guarded("verify_release") { nativeVerifyRelease(version, platform, sha256, signature) } == true

    internal fun sha256File(path: String): String? =
        guarded("sha256_file") { nativeSha256File(path).takeIf(String::isNotEmpty) }

    internal fun queueRule(
        action: Int, count: Int, current: Int, mode: Int = 0,
        argument: Int = 0, flags: Int = 0, seed: Long = 0L,
    ): Int? = guarded("queue_rule") {
        nativeQueueRule(action, count, current, mode, argument, flags, seed)
    }

    internal data class QueueChange(val current: Int, val position: Int, val appended: List<Int>, val order: List<Int> = emptyList())

    internal fun openClientQueue(): Long = guarded("open_client_queue") { nativeClientQueueOpen() } ?: 0

    internal fun closeClientQueue(handle: Long) {
        if (handle != 0L) guarded("close_client_queue") { nativeClientQueueClose(handle) }
    }

    internal fun queueEnvelope(handle: Long, command: JSONObject) = guarded("client_queue") {
        JSONObject(nativeClientQueueCall(handle, command.toString()))
    }

    internal fun clientQueueCall(handle: Long, op: String, args: JSONObject.() -> Unit): QueueChange? = guarded("client_queue") {
        val command = JSONObject().put("op", op).apply(args)
        val response = requireNotNull(queueEnvelope(handle, command))
        check(response.getBoolean("ok")) { response.optString("error") }
        val data = response.getJSONObject("data")
        val appended = data.optJSONArray("appended")
        val order = data.optJSONArray("order")
        QueueChange(data.getInt("current"), data.getInt("position"),
            appended?.let { List(it.length(), it::getInt) }.orEmpty(),
            order?.let { List(it.length(), it::getInt) }.orEmpty())
    }

    internal fun clientPolicy(op: String, args: JSONObject.() -> Unit): Any? = guarded("client_policy") {
        val command = JSONObject().put("op", op).apply(args)
        policyResult(command)
    }

    internal fun writeOutcome(response: JSONObject, expected: List<String>? = null): JSONObject? =
        clientPolicy("write_outcome") {
            put("targets", response.getJSONArray("targets"))
            if (expected != null) put("expected", JSONArray(expected))
        } as? JSONObject

    internal fun policyEnvelope(command: JSONObject) = guarded("client_policy") {
        JSONObject(nativeClientPolicy(command.toString()))
    }

    internal fun policyResult(command: JSONObject): Any? = guarded("client_policy") {
        val response = requireNotNull(policyEnvelope(command))
        check(response.getBoolean("ok")) { response.optString("error") }
        response.get("data")
    }

    internal fun parseLyrics(lrc: String, translation: String?): List<LyricLine>? = guarded("lyrics_parse") {
        val command = JSONObject().put("lrc", lrc).put("translation", translation).put("bake_offset", true)
        val response = JSONObject(nativeLyricsParse(command.toString()))
        check(response.getBoolean("ok")) { response.optString("error") }
        val data = response.getJSONObject("data")
        val plain = data.getJSONArray("plain_lines")
        if (plain.length() > 0) return@guarded List(plain.length()) { LyricLine(-1, -1, plain.getString(it)) }
        val lines = data.getJSONArray("lines")
        List(lines.length()) { index ->
            val line = lines.getJSONObject(index)
            val words = line.getJSONArray("words")
            LyricLine(
                line.getLong("start_ms"), line.getLong("end_ms"), line.getString("text"),
                if (line.isNull("translation")) null else line.getString("translation"),
                List(words.length()) { wordIndex ->
                    val word = words.getJSONObject(wordIndex)
                    LyricWord(word.getLong("start_ms"), word.getLong("end_ms"), word.getString("text"))
                },
            )
        }
    }

    fun coreVersion(): String = if (nativeLoaded) {
        runCatching { nativeCoreVersion() }.getOrDefault("tf-core-kotlin-fallback")
    } else {
        "tf-core-kotlin-fallback"
    }

    fun normalizeCacheKey(ref: String, quality: String): String {
        return if (nativeLoaded) {
            runCatching { nativeNormalizeCacheKey(ref, quality) }.getOrElse { "${ref}_$quality" }
        } else {
            "${ref.replace(Regex("[^A-Za-z0-9_-]"), "_")}_$quality"
        }
    }

    /** 使用与 Go 服务端同源的 `t2s.txt` 将繁体转为简体。 */
    fun toSimplified(text: String): String {
        if (!nativeLoaded || text.isEmpty()) return text
        return runCatching { nativeToSimplified(text) }.getOrDefault(text)
    }

    /** 使用与 Go 服务端同源的简繁+合唱拆词规则判断演唱者是否命中目标歌手。 */
    fun artistMatch(credit: String, want: String): Boolean? {
        if (!nativeLoaded) return null
        return runCatching { nativeArtistMatch(credit, want) }.getOrNull()
    }

    /** 打开或创建 Rust bundled SQLite 曲库镜像（返回原生句柄；未加载 `.so` 时返回 0L）。 */
    fun openLibrary(dbPath: String): Long {
        if (!nativeLoaded) return 0L
        return runCatching { nativeOpenLibrary(dbPath) }.getOrDefault(0L)
    }

    fun closeLibrary(handle: Long) {
        if (!nativeLoaded || handle == 0L) return
        runCatching { nativeCloseLibrary(handle) }
    }

    fun openMirror(path: String): Long =
        if (nativeLoaded) runCatching { nativeMirrorOpen(path) }.getOrDefault(0L) else 0L

    fun closeMirror(handle: Long) {
        if (nativeLoaded && handle != 0L) runCatching { nativeMirrorClose(handle) }
    }

    fun mirrorCall(handle: Long, command: String): JSONObject? {
        if (!nativeLoaded || handle == 0L) return null
        return runCatching { JSONObject(nativeMirrorCall(handle, command)) }.getOrNull()
    }

    /** 将服务端 `/api/client/v1/library/sync` 原始响应页原子落入 SQLite，并建 FTS5/拼音/简繁索引。 */
    fun applySyncPageJson(handle: Long, deltaJson: String, isFirstPage: Boolean): JSONObject? {
        if (!nativeLoaded || handle == 0L) return null
        return runCatching { JSONObject(nativeApplySyncPageJson(handle, deltaJson, isFirstPage)) }.getOrNull()
    }

    fun replacePlaylistsJson(handle: Long, playlistsJson: String): Boolean {
        if (!nativeLoaded || handle == 0L) return false
        return runCatching { nativeReplacePlaylistsJson(handle, playlistsJson) }.getOrDefault(false)
    }

    fun getLibraryStatsJson(handle: Long): JSONObject? {
        if (!nativeLoaded || handle == 0L) return null
        return runCatching { JSONObject(nativeGetLibraryStatsJson(handle)) }.getOrNull()
    }

    fun listTracksPageJson(handle: Long, offset: Int, limit: Int): JSONObject? {
        if (!nativeLoaded || handle == 0L) return null
        return runCatching { JSONObject(nativeListTracksPageJson(handle, offset, limit)) }.getOrNull()
    }

    fun tracksByAlbumJson(handle: Long, albumId: String): JSONObject? {
        if (!nativeLoaded || handle == 0L) return null
        return runCatching { JSONObject(nativeTracksByAlbumJson(handle, albumId)) }.getOrNull()
    }

    fun tracksByArtistJson(handle: Long, artistName: String): JSONObject? {
        if (!nativeLoaded || handle == 0L) return null
        return runCatching { JSONObject(nativeTracksByArtistJson(handle, artistName)) }.getOrNull()
    }

    fun searchTracksJson(handle: Long, query: String, limit: Int = 200): JSONObject? {
        if (!nativeLoaded || handle == 0L) return null
        return runCatching { JSONObject(nativeSearchTracksJson(handle, query, limit)) }.getOrNull()
    }

    fun sourceDisplayName(catalogJson: String, source: String, origin: String): String? {
        if (!nativeLoaded) return null
        return runCatching { nativeSourceDisplayName(catalogJson, source, origin) }.getOrNull()
    }

    @JvmStatic
    private external fun nativeCoreVersion(): String
    private external fun nativeVerifyRelease(version: String, platform: String, sha256: String, signature: String): Boolean
    private external fun nativeSha256File(path: String): String
    private external fun nativeClientQueueOpen(): Long
    private external fun nativeClientQueueClose(handle: Long)
    private external fun nativeClientQueueCall(handle: Long, command: String): String
    private external fun nativeLyricsParse(command: String): String
    private external fun nativeClientPolicy(command: String): String
    internal fun openDsp(rate: Int, channels: Int) = guarded("dsp_open") { nativeDspOpen(rate, channels) } ?: 0L
    internal fun closeDsp(handle: Long) = guarded("dsp_close") { nativeDspClose(handle) }
    internal fun processDsp(handle: Long, pcm: ByteBuffer, length: Int, settings: FloatArray?, stats: FloatArray) =
        !pcm.isReadOnly && pcm.isDirect && pcm.position() == 0 && length <= pcm.limit() &&
            guarded("dsp_process") { nativeDspProcess(handle, pcm, length, settings, stats) } == true

    private external fun nativeDspOpen(rate: Int, channels: Int): Long
    private external fun nativeDspClose(handle: Long)
    private external fun nativeDspProcess(handle: Long, pcm: ByteBuffer, length: Int, settings: FloatArray?, stats: FloatArray): Boolean

    @JvmStatic
    private external fun nativeQueueRule(
        action: Int, count: Int, current: Int, mode: Int, argument: Int, flags: Int, seed: Long,
    ): Int

    @JvmStatic
    private external fun nativeNormalizeCacheKey(ref: String, quality: String): String

    @JvmStatic
    private external fun nativeToSimplified(text: String): String

    @JvmStatic
    private external fun nativeArtistMatch(credit: String, want: String): Boolean

    @JvmStatic
    private external fun nativeOpenLibrary(dbPath: String): Long

    @JvmStatic
    private external fun nativeCloseLibrary(handle: Long)

    @JvmStatic
    private external fun nativeMirrorOpen(path: String): Long

    @JvmStatic
    private external fun nativeMirrorClose(handle: Long)

    @JvmStatic
    private external fun nativeMirrorCall(handle: Long, command: String): String

    @JvmStatic
    private external fun nativeApplySyncPageJson(handle: Long, deltaJson: String, isFirstPage: Boolean): String

    @JvmStatic
    private external fun nativeReplacePlaylistsJson(handle: Long, playlistsJson: String): Boolean

    @JvmStatic
    private external fun nativeGetLibraryStatsJson(handle: Long): String

    @JvmStatic
    private external fun nativeListTracksPageJson(handle: Long, offset: Int, limit: Int): String

    @JvmStatic
    private external fun nativeTracksByAlbumJson(handle: Long, albumId: String): String

    @JvmStatic
    private external fun nativeTracksByArtistJson(handle: Long, artistName: String): String

    @JvmStatic
    private external fun nativeSearchTracksJson(handle: Long, query: String, limit: Int): String

    @JvmStatic
    private external fun nativeSourceDisplayName(catalogJson: String, source: String, origin: String): String
}

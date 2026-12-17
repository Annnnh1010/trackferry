package com.trackferry.nativeapp.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class AudioCacheEntry(
    val trackId: String,
    val filePath: String,
    val sizeBytes: Long,
    val etag: String = "",
    val quality: String = "original",
    val isPinned: Boolean = false,
    val lastAccessedMs: Long = System.currentTimeMillis(),
    val status: String = AudioCacheManager.STATUS_COMPLETE,
)

data class CacheStats(
    val usedBytes: Long = 0L,
    val limitBytes: Long = AudioCacheManager.DEFAULT_LIMIT_BYTES,
    val cachedTrackCount: Int = 0,
    val pinnedTrackCount: Int = 0,
) {
    val usedMb: Int get() = (usedBytes / (1024L * 1024L)).toInt()
    val limitMb: Int get() = (limitBytes / (1024L * 1024L)).toInt().coerceAtLeast(1)
}

/**
 * 音频缓存索引持久化抽象：
 * - Android 运行时使用 `SqliteCacheIndexStore`（`trackferry_cache.db`）；
 * - 纯 JVM 单元测试使用 `InMemoryCacheIndexStore`。
 */
interface CacheIndexStore {
    fun get(trackId: String): AudioCacheEntry?
    fun get(trackId: String, quality: String): AudioCacheEntry? = get(trackId)?.takeIf { it.quality == quality }
    fun getAll(): List<AudioCacheEntry>
    fun upsert(entry: AudioCacheEntry)
    fun touch(trackId: String, timestampMs: Long)
    fun touch(trackId: String, quality: String, timestampMs: Long) = touch(trackId, timestampMs)
    fun delete(trackId: String)
    fun delete(trackId: String, quality: String) = delete(trackId)
}

class InMemoryCacheIndexStore : CacheIndexStore {
    private val map = ConcurrentHashMap<String, AudioCacheEntry>()

    private fun key(trackId: String, quality: String): String = "$trackId@@${quality.ifBlank { "original" }}"

    override fun get(trackId: String): AudioCacheEntry? =
        map[key(trackId, "original")] ?: map.values.firstOrNull { it.trackId == trackId }

    override fun get(trackId: String, quality: String): AudioCacheEntry? = map[key(trackId, quality)]

    override fun getAll(): List<AudioCacheEntry> = map.values.toList()

    override fun upsert(entry: AudioCacheEntry) {
        map[key(entry.trackId, entry.quality)] = entry
    }

    override fun touch(trackId: String, timestampMs: Long) {
        map.keys.filter { it.startsWith("$trackId@@") }.forEach { k ->
            map.computeIfPresent(k) { _, old -> old.copy(lastAccessedMs = timestampMs) }
        }
    }

    override fun touch(trackId: String, quality: String, timestampMs: Long) {
        map.computeIfPresent(key(trackId, quality)) { _, old -> old.copy(lastAccessedMs = timestampMs) }
    }

    override fun delete(trackId: String) {
        map.keys.filter { it.startsWith("$trackId@@") }.forEach { map.remove(it) }
    }

    override fun delete(trackId: String, quality: String) {
        map.remove(key(trackId, quality))
    }
}

class SqliteCacheIndexStore(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION),
    CacheIndexStore {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS $TABLE_NAME (
                track_id TEXT NOT NULL,
                file_path TEXT NOT NULL,
                size_bytes INTEGER NOT NULL DEFAULT 0,
                etag TEXT NOT NULL DEFAULT '',
                quality TEXT NOT NULL DEFAULT 'original',
                is_pinned INTEGER NOT NULL DEFAULT 0,
                last_accessed_ms INTEGER NOT NULL DEFAULT 0,
                status TEXT NOT NULL DEFAULT 'complete',
                PRIMARY KEY (track_id, quality)
            )
            """.trimIndent()
        )
        db.execSQL(
            "CREATE INDEX IF NOT EXISTS idx_audio_cache_lru ON $TABLE_NAME (is_pinned, last_accessed_ms)"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE $TABLE_NAME RENAME TO ${TABLE_NAME}_v1")
            onCreate(db)
            db.execSQL(
                """
                INSERT OR REPLACE INTO $TABLE_NAME (track_id, file_path, size_bytes, etag, quality, is_pinned, last_accessed_ms, status)
                SELECT track_id, file_path, size_bytes, etag, quality, is_pinned, last_accessed_ms, status FROM ${TABLE_NAME}_v1
                """.trimIndent()
            )
            db.execSQL("DROP TABLE IF EXISTS ${TABLE_NAME}_v1")
        }
    }

    @Synchronized
    override fun get(trackId: String): AudioCacheEntry? {
        return get(trackId, "original") ?: runCatching {
            readableDatabase.query(
                TABLE_NAME,
                COLUMNS,
                "track_id = ?",
                arrayOf(trackId),
                null,
                null,
                "last_accessed_ms DESC",
                "1",
            ).use { cursor ->
                if (!cursor.moveToFirst()) return null
                cursorToEntry(cursor)
            }
        }.getOrNull()
    }

    @Synchronized
    override fun get(trackId: String, quality: String): AudioCacheEntry? {
        val q = quality.ifBlank { "original" }
        return runCatching {
            readableDatabase.query(
                TABLE_NAME,
                COLUMNS,
                "track_id = ? AND quality = ?",
                arrayOf(trackId, q),
                null,
                null,
                null,
                "1",
            ).use { cursor ->
                if (!cursor.moveToFirst()) return null
                cursorToEntry(cursor)
            }
        }.getOrNull()
    }

    @Synchronized
    override fun getAll(): List<AudioCacheEntry> {
        return runCatching {
            val result = mutableListOf<AudioCacheEntry>()
            readableDatabase.query(
                TABLE_NAME,
                COLUMNS,
                null,
                null,
                null,
                null,
                "last_accessed_ms ASC",
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    result.add(cursorToEntry(cursor))
                }
            }
            result
        }.getOrDefault(emptyList())
    }

    @Synchronized
    override fun upsert(entry: AudioCacheEntry) {
        runCatching {
            val cv = ContentValues().apply {
                put("track_id", entry.trackId)
                put("file_path", entry.filePath)
                put("size_bytes", entry.sizeBytes)
                put("etag", entry.etag)
                put("quality", entry.quality.ifBlank { "original" })
                put("is_pinned", if (entry.isPinned) 1 else 0)
                put("last_accessed_ms", entry.lastAccessedMs)
                put("status", entry.status)
            }
            writableDatabase.insertWithOnConflict(TABLE_NAME, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
        }
    }

    @Synchronized
    override fun touch(trackId: String, timestampMs: Long) {
        runCatching {
            val cv = ContentValues().apply {
                put("last_accessed_ms", timestampMs)
            }
            writableDatabase.update(TABLE_NAME, cv, "track_id = ?", arrayOf(trackId))
        }
    }

    @Synchronized
    override fun touch(trackId: String, quality: String, timestampMs: Long) {
        runCatching {
            val cv = ContentValues().apply {
                put("last_accessed_ms", timestampMs)
            }
            writableDatabase.update(TABLE_NAME, cv, "track_id = ? AND quality = ?", arrayOf(trackId, quality.ifBlank { "original" }))
        }
    }

    @Synchronized
    override fun delete(trackId: String) {
        runCatching {
            writableDatabase.delete(TABLE_NAME, "track_id = ?", arrayOf(trackId))
        }
    }

    @Synchronized
    override fun delete(trackId: String, quality: String) {
        runCatching {
            writableDatabase.delete(TABLE_NAME, "track_id = ? AND quality = ?", arrayOf(trackId, quality.ifBlank { "original" }))
        }
    }

    private fun cursorToEntry(c: android.database.Cursor): AudioCacheEntry {
        return AudioCacheEntry(
            trackId = c.getString(0),
            filePath = c.getString(1),
            sizeBytes = c.getLong(2),
            etag = c.getString(3) ?: "",
            quality = c.getString(4) ?: "original",
            isPinned = c.getInt(5) != 0,
            lastAccessedMs = c.getLong(6),
            status = c.getString(7) ?: AudioCacheManager.STATUS_COMPLETE,
        )
    }

    companion object {
        private const val DB_NAME = "trackferry_cache.db"
        private const val DB_VERSION = 2
        private const val TABLE_NAME = "audio_cache_entries"
        private val COLUMNS = arrayOf(
            "track_id",
            "file_path",
            "size_bytes",
            "etag",
            "quality",
            "is_pinned",
            "last_accessed_ms",
            "status",
        )
    }
}

/**
 * 全端唯一的真实磁盘音频缓存与下载池：
 * - SQLite 持久化索引（`trackferry_cache.db`），同时提供纯 JVM 可测接口；
 * - HTTP `Range` 断点续传下载到 `.part` 临时文件，校验完成后原子落盘；
 * - LRU 容量上限自动淘汰（默认 2GB），绝对保护 `isPinned = true` 的显式离线下载曲目；
 * - 仅 Wi-Fi 下载无损守卫（检测 `NET_CAPABILITY_NOT_METERED`）。
 */
class AudioCacheManager(
    private val cacheDir: File,
    private val indexStore: CacheIndexStore,
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build(),
    initialLimitBytes: Long = DEFAULT_LIMIT_BYTES,
    private val isUnmeteredNetwork: () -> Boolean = { true },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val lock = Any()

    @Volatile
    private var limitBytes: Long = initialLimitBytes.coerceAtLeast(1024L)

    private val _cacheStats = MutableStateFlow(CacheStats(limitBytes = limitBytes))
    val cacheStats: StateFlow<CacheStats> = _cacheStats.asStateFlow()

    private val _downloadProgress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val downloadProgress: StateFlow<Map<String, Float>> = _downloadProgress.asStateFlow()

    init {
        if (!cacheDir.exists()) {
            cacheDir.mkdirs()
        }
        refreshStats()
    }

    fun setLimitBytes(newLimitBytes: Long) {
        limitBytes = newLimitBytes.coerceAtLeast(1024L)
        evictIfNeeded()
        refreshStats()
    }

    fun setLimitMb(limitMb: Int) {
        setLimitBytes(limitMb.coerceAtLeast(16).toLong() * 1024L * 1024L)
    }

    /**
     * 查找已落盘且完整的本地音频文件，命中后更新最近访问时间（LRU）。
     * 指定 `quality` 时严格按 `(trackId, quality)` 命中，防止切换音质后仍播旧码率文件。
     */
    fun getCompleteFile(trackId: String, quality: String? = null): File? {
        if (trackId.isBlank()) return null
        val entry = if (quality.isNullOrBlank()) {
            indexStore.get(trackId)
        } else {
            indexStore.get(trackId, quality)
        } ?: return null
        if (entry.status != STATUS_COMPLETE) return null
        val file = File(entry.filePath)
        if (!file.isFile || file.length() <= 0L) {
            indexStore.delete(trackId, entry.quality)
            refreshStats()
            return null
        }
        indexStore.touch(trackId, entry.quality, clockMs())
        return file
    }

    /**
     * 根据流媒体或下载 URL 提取 `trackId` 与 `quality` 并查询完整缓存。
     * 支持 `/api/client/v1/stream/<trackRef>?quality=...` 与 `/api/client/v1/download/<trackRef>?quality=...`。
     */
    fun getCompleteFileByUri(uriString: String): File? {
        val trackId = extractTrackIdFromUri(uriString) ?: return null
        val quality = extractQualityFromUri(uriString)
        return getCompleteFile(trackId, quality)
    }

    /**
     * 返回所有已固定离线下载的曲目 ID。
     */
    fun getPinnedTrackIds(): Set<String> {
        return indexStore.getAll()
            .asSequence()
            .filter { it.isPinned && it.status == STATUS_COMPLETE && File(it.filePath).isFile }
            .map { it.trackId }
            .toSet()
    }

    /**
     * 直接写入/注册本地文件到缓存池（用于本地播放缓存或测试）。
     */
    fun putLocalFile(
        trackId: String,
        sourceBytes: ByteArray,
        quality: String = "original",
        isPinned: Boolean = false,
        etag: String = "",
    ): File {
        synchronized(lock) {
            if (!cacheDir.exists()) cacheDir.mkdirs()
            val target = finalFileFor(trackId, quality)
            target.writeBytes(sourceBytes)
            indexStore.upsert(
                AudioCacheEntry(
                    trackId = trackId,
                    filePath = target.absolutePath,
                    sizeBytes = target.length(),
                    etag = etag,
                    quality = quality,
                    isPinned = isPinned,
                    lastAccessedMs = clockMs(),
                    status = STATUS_COMPLETE,
                )
            )
            evictIfNeeded()
            refreshStats()
            return target
        }
    }

    /**
     * HTTP `Range` 断点续传下载：
     * - 已有 `.part` 临时文件时发送 `Range: bytes=<offset>-` 续传；
     * - 校验完成后原子重命名为最终文件并更新 SQLite；
     * - 若开启 `wifiOnlyLossless` 且请求无损原音但当前非不计费 Wi-Fi，拒绝下载。
     */
    suspend fun downloadTrack(
        trackId: String,
        url: String,
        quality: String = "original",
        isPinned: Boolean = true,
        authToken: String = "",
        wifiOnlyLossless: Boolean = false,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val normalizedQuality = quality.ifBlank { "original" }
            val existing = getCompleteFile(trackId, normalizedQuality)
            if (existing != null) {
                val old = indexStore.get(trackId, normalizedQuality)
                if (isPinned && old != null && !old.isPinned) {
                    indexStore.upsert(old.copy(isPinned = true, lastAccessedMs = clockMs()))
                    refreshStats()
                }
                return@runCatching existing
            }

            if (wifiOnlyLossless && normalizedQuality.equals("original", ignoreCase = true) && !isUnmeteredNetwork()) {
                throw IllegalStateException("已开启「仅 Wi-Fi 下载无损」，当前为计费网络，已暂停无损下载")
            }

            if (!cacheDir.exists()) cacheDir.mkdirs()
            val partFile = partFileFor(trackId, normalizedQuality)
            val finalFile = finalFileFor(trackId, normalizedQuality)
            val prevEntry = indexStore.get(trackId, normalizedQuality)
            val prevEtag = prevEntry?.etag.orEmpty()

            var attempt = 0
            while (attempt < 2) {
                attempt++
                val existingOffset = if (partFile.isFile) partFile.length() else 0L
                indexStore.upsert(
                    AudioCacheEntry(
                        trackId = trackId,
                        filePath = partFile.absolutePath,
                        sizeBytes = existingOffset,
                        etag = prevEtag,
                        quality = normalizedQuality,
                        isPinned = isPinned,
                        lastAccessedMs = clockMs(),
                        status = STATUS_DOWNLOADING,
                    )
                )
                updateProgress(trackId, if (existingOffset > 0L) 0.05f else 0f)

                val reqBuilder = Request.Builder().url(url).get()
                if (authToken.isNotBlank()) {
                    reqBuilder.header("Authorization", "Bearer $authToken")
                }
                if (existingOffset > 0L) {
                    reqBuilder.header("Range", "bytes=$existingOffset-")
                    if (prevEtag.isNotBlank()) {
                        reqBuilder.header("If-Range", prevEtag)
                    }
                } else if (prevEtag.isNotBlank() && finalFile.isFile) {
                    reqBuilder.header("If-None-Match", prevEtag)
                }

                var shouldRetryClean = false
                val committed = okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (resp.code == 304 && finalFile.isFile) {
                        indexStore.upsert(
                            AudioCacheEntry(
                                trackId = trackId,
                                filePath = finalFile.absolutePath,
                                sizeBytes = finalFile.length(),
                                etag = resp.header("ETag").orEmpty().ifBlank { prevEtag },
                                quality = normalizedQuality,
                                isPinned = isPinned,
                                lastAccessedMs = clockMs(),
                                status = STATUS_COMPLETE,
                            )
                        )
                        refreshStats()
                        clearProgress(trackId)
                        return@use finalFile
                    }
                    if (resp.code == 416) {
                        // 收到 416 说明本地 .part 偏移已与服务端长度不一致，绝不把可能损坏的 .part 直接落盘，删除后整包重下
                        if (partFile.exists()) partFile.delete()
                        if (attempt < 2) {
                            shouldRetryClean = true
                            return@use null
                        }
                        throw IOException("下载范围无效（HTTP 416），已清理残留临时文件")
                    }
                    if (!resp.isSuccessful && resp.code != 206) {
                        throw IOException("下载失败：HTTP ${resp.code}")
                    }

                    val isPartial = resp.code == 206 && existingOffset > 0L
                    val body = resp.body ?: throw IOException("服务端返回空音频流")
                    val contentLength = body.contentLength()
                    val totalExpected = parseTotalLengthFromContentRange(resp.header("Content-Range"))
                        ?: if (contentLength > 0L) {
                            if (isPartial) existingOffset + contentLength else contentLength
                        } else {
                            -1L
                        }

                    var written = if (isPartial) existingOffset else 0L
                    body.byteStream().use { input ->
                        FileOutputStream(partFile, isPartial).use { output ->
                            val buffer = ByteArray(16 * 1024)
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                output.write(buffer, 0, read)
                                written += read
                                if (totalExpected > 0L) {
                                    updateProgress(trackId, (written.toFloat() / totalExpected.toFloat()).coerceIn(0f, 0.99f))
                                }
                            }
                            output.flush()
                        }
                    }

                    if (totalExpected > 0L && partFile.length() != totalExpected) {
                        throw IOException("音频下载不完整：期望 $totalExpected 字节，实际 ${partFile.length()} 字节")
                    }

                    commitPartFile(trackId, partFile, finalFile, normalizedQuality, isPinned, resp.header("ETag").orEmpty())
                    finalFile
                }
                if (committed != null) return@runCatching committed
                if (!shouldRetryClean) break
            }
            throw IOException("音频下载失败")
        }.onFailure {
            clearProgress(trackId)
        }
    }

    private fun commitPartFile(
        trackId: String,
        partFile: File,
        finalFile: File,
        quality: String,
        isPinned: Boolean,
        etag: String,
    ) {
        synchronized(lock) {
            if (finalFile.exists()) finalFile.delete()
            val renamed = partFile.renameTo(finalFile)
            if (!renamed) {
                partFile.copyTo(finalFile, overwrite = true)
                partFile.delete()
            }
            indexStore.upsert(
                AudioCacheEntry(
                    trackId = trackId,
                    filePath = finalFile.absolutePath,
                    sizeBytes = finalFile.length(),
                    etag = etag,
                    quality = quality,
                    isPinned = isPinned,
                    lastAccessedMs = clockMs(),
                    status = STATUS_COMPLETE,
                )
            )
            evictIfNeeded()
            refreshStats()
            clearProgress(trackId)
        }
    }

    /**
     * LRU 容量上限自动淘汰：
     * 仅按 `lastAccessedMs` 从旧到新淘汰 `isPinned == false` 的临时缓存，
     * 绝对保护显式离线下载（`isPinned == true`）曲目。
     */
    fun evictIfNeeded(): Long {
        synchronized(lock) {
            val all = indexStore.getAll()
            var total = all.filter { it.status == STATUS_COMPLETE }.sumOf { it.sizeBytes }
            if (total <= limitBytes) return 0L

            val candidates = all
                .filter { !it.isPinned && it.status == STATUS_COMPLETE }
                .sortedBy { it.lastAccessedMs }

            var freed = 0L
            for (entry in candidates) {
                if (total <= limitBytes) break
                val file = File(entry.filePath)
                if (file.exists()) file.delete()
                indexStore.delete(entry.trackId, entry.quality)
                total -= entry.sizeBytes
                freed += entry.sizeBytes
            }
            refreshStats()
            return freed
        }
    }

    /**
     * 一键清理所有非固定（临时播放）缓存，绝对保留显式离线下载曲目。
     */
    fun clearTemporaryCache(): Long {
        synchronized(lock) {
            val all = indexStore.getAll()
            var freed = 0L
            for (entry in all) {
                if (entry.isPinned) continue
                val file = File(entry.filePath)
                if (file.exists()) file.delete()
                indexStore.delete(entry.trackId, entry.quality)
                freed += entry.sizeBytes
            }
            // 同时清理孤立的 .part 临时文件
            cacheDir.listFiles()?.forEach { f ->
                if (f.name.endsWith(".part")) {
                    freed += f.length()
                    f.delete()
                }
            }
            refreshStats()
            return freed
        }
    }

    /** 换了另一台服务端：曲目编号会重号，旧文件留着会放错歌，包括已下载的。 */
    fun clearAll() {
        synchronized(lock) {
            indexStore.getAll().forEach { entry ->
                File(entry.filePath).delete()
                indexStore.delete(entry.trackId, entry.quality)
            }
            cacheDir.listFiles()?.forEach { f ->
                if (f.name.endsWith(".part") || f.name.endsWith(".audio")) f.delete()
            }
            refreshStats()
        }
    }

    fun removeTrack(trackId: String): Boolean {
        synchronized(lock) {
            val matched = indexStore.getAll().filter { it.trackId == trackId }
            if (matched.isEmpty()) return false
            matched.forEach { File(it.filePath).delete() }
            indexStore.delete(trackId)
            refreshStats()
            return true
        }
    }

    fun partFileFor(trackId: String, quality: String = "original"): File {
        return File(cacheDir, "${sanitizeFileName(trackId)}_${sanitizeFileName(quality)}.part")
    }

    fun finalFileFor(trackId: String, quality: String = "original"): File {
        return File(cacheDir, "${sanitizeFileName(trackId)}_${sanitizeFileName(quality)}.audio")
    }

    fun refreshStats() {
        val entries = indexStore.getAll().filter { it.status == STATUS_COMPLETE }
        val used = entries.sumOf { entry ->
            val f = File(entry.filePath)
            if (f.isFile) f.length() else entry.sizeBytes
        }
        val pinnedCount = entries.count { it.isPinned }
        _cacheStats.value = CacheStats(
            usedBytes = used,
            limitBytes = limitBytes,
            cachedTrackCount = entries.size,
            pinnedTrackCount = pinnedCount,
        )
    }

    private fun updateProgress(trackId: String, progress: Float) {
        _downloadProgress.update { it + (trackId to progress.coerceIn(0f, 1f)) }
    }

    private fun clearProgress(trackId: String) {
        _downloadProgress.update { it - trackId }
    }

    companion object {
        const val DEFAULT_LIMIT_BYTES: Long = 2L * 1024L * 1024L * 1024L // 2GB
        const val STATUS_DOWNLOADING = "downloading"
        const val STATUS_COMPLETE = "complete"

        fun createAndroid(
            context: Context,
            okHttpClient: OkHttpClient,
            initialLimitMb: Int = 2048,
        ): AudioCacheManager {
            val appCtx = context.applicationContext
            val dir = File(appCtx.filesDir, "audio_cache")
            return AudioCacheManager(
                cacheDir = dir,
                indexStore = SqliteCacheIndexStore(appCtx),
                okHttpClient = okHttpClient,
                initialLimitBytes = initialLimitMb.coerceAtLeast(64).toLong() * 1024L * 1024L,
                isUnmeteredNetwork = { isUnmeteredAndroidNetwork(appCtx) },
            )
        }

        fun isUnmeteredAndroidNetwork(context: Context): Boolean {
            return runCatching {
                val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                    ?: return true
                val active = cm.activeNetwork ?: return false
                val caps = cm.getNetworkCapabilities(active) ?: return false
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            }.getOrDefault(true)
        }

        fun extractTrackIdFromUri(uriString: String): String? {
            if (uriString.isBlank()) return null
            val withoutQuery = uriString.substringBefore('?')
            val markers = listOf("/api/client/v1/stream/", "/api/client/v1/download/")
            for (marker in markers) {
                val idx = withoutQuery.indexOf(marker)
                if (idx >= 0) {
                    val segment = withoutQuery.substring(idx + marker.length).substringBefore('/')
                    if (segment.isNotBlank()) {
                        return runCatching { URLDecoder.decode(segment, "UTF-8") }.getOrDefault(segment)
                    }
                }
            }
            return null
        }

        fun extractQualityFromUri(uriString: String): String? {
            val query = uriString.substringAfter('?', "")
            if (query.isBlank()) return null
            return query.split('&')
                .mapNotNull { part ->
                    val kv = part.split('=', limit = 2)
                    if (kv.size == 2 && kv[0] == "quality") {
                        runCatching { URLDecoder.decode(kv[1], "UTF-8") }.getOrDefault(kv[1])
                    } else null
                }
                .firstOrNull { it.isNotBlank() }
        }

        internal fun parseTotalLengthFromContentRange(header: String?): Long? {
            if (header.isNullOrBlank()) return null
            val slashIdx = header.lastIndexOf('/')
            if (slashIdx < 0) return null
            return header.substring(slashIdx + 1).trim().toLongOrNull()
        }

        private fun sanitizeFileName(raw: String): String {
            return raw.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(80).ifBlank { "track" }
        }
    }
}

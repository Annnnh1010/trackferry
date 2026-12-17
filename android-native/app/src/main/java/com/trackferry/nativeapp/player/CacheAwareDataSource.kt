package com.trackferry.nativeapp.player

import android.content.Context
import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.data.AudioCacheManager
import okhttp3.OkHttpClient
import java.io.File

/**
 * 统一缓存感知 Media3 DataSource：
 * - 优先查询 `AudioCacheManager.getCompleteFile`（支持 URI 路径与 `DataSpec.key` 双重解析），
 *   命中本地完整文件直接走零网络开销的 `FileDataSource`（0ms 秒开零缓冲）；
 * - 未命中走 `OkHttpDataSource`（支持 HTTP `Range`），并自动附带最新 `Authorization: Bearer` 头。
 */
@UnstableApi
class CacheAwareDataSourceFactory(
    private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val cacheResolver: (Uri) -> File? = { null },
    private val audioCacheManager: AudioCacheManager? = null,
    private val tokenProvider: (() -> String)? = null,
) : DataSource.Factory {

    private val resolvedCacheManager: AudioCacheManager?
        get() = audioCacheManager ?: (context.applicationContext as? TrackFerryApp)?.audioCacheManager

    private val resolvedTokenProvider: () -> String = tokenProvider ?: {
        (context.applicationContext as? TrackFerryApp)?.serverConfig?.value?.deviceToken.orEmpty()
    }

    private val httpFactory = OkHttpDataSource.Factory(okHttpClient)
    private val defaultFactory = DefaultDataSource.Factory(context, httpFactory)

    override fun createDataSource(): DataSource {
        return CacheAwareDataSource(
            fileDataSource = FileDataSource(),
            upstream = defaultFactory.createDataSource(),
            cacheResolver = { dataSpec ->
                val uriStr = dataSpec.uri.toString()
                val reqQuality = AudioCacheManager.extractQualityFromUri(uriStr)
                cacheResolver(dataSpec.uri)
                    ?: dataSpec.key?.takeIf { it.isNotBlank() }?.let { rawKey ->
                        val parts = rawKey.split("@@", limit = 2)
                        if (parts.size == 2) {
                            resolvedCacheManager?.getCompleteFile(parts[0], parts[1])
                        } else {
                            resolvedCacheManager?.getCompleteFile(rawKey, reqQuality)
                        }
                    }
                    ?: resolvedCacheManager?.getCompleteFileByUri(uriStr)
            },
            tokenProvider = resolvedTokenProvider,
        )
    }
}

@UnstableApi
private class CacheAwareDataSource(
    private val fileDataSource: FileDataSource,
    private val upstream: DataSource,
    private val cacheResolver: (DataSpec) -> File?,
    private val tokenProvider: () -> String,
) : DataSource {

    private var active: DataSource? = null

    override fun addTransferListener(transferListener: TransferListener) {
        fileDataSource.addTransferListener(transferListener)
        upstream.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val cachedFile = cacheResolver(dataSpec)?.takeIf { it.isFile && it.length() > 0L }
        return if (cachedFile != null) {
            active = fileDataSource
            val localSpec = dataSpec.buildUpon()
                .setUri(Uri.fromFile(cachedFile))
                .build()
            fileDataSource.open(localSpec)
        } else {
            active = upstream
            val scheme = dataSpec.uri.scheme?.lowercase().orEmpty()
            val token = tokenProvider()
            val upstreamSpec = if (
                (scheme == "http" || scheme == "https") &&
                token.isNotBlank() &&
                dataSpec.httpRequestHeaders.keys.none { it.equals("Authorization", ignoreCase = true) }
            ) {
                val mergedHeaders = HashMap<String, String>(dataSpec.httpRequestHeaders).apply {
                    put("Authorization", "Bearer $token")
                }
                dataSpec.buildUpon()
                    .setHttpRequestHeaders(mergedHeaders)
                    .build()
            } else {
                dataSpec
            }
            upstream.open(upstreamSpec)
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        return active?.read(buffer, offset, length) ?: -1
    }

    override fun getUri(): Uri? = active?.uri

    override fun close() {
        runCatching { active?.close() }
        active = null
    }
}

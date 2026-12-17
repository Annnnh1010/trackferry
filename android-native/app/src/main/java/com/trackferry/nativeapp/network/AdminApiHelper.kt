package com.trackferry.nativeapp.network

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.model.RouteKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 统一管理页 HTTP 客户端：
 * - 优先使用 `RouteSelector` 选出的当前可用基地址（内外网自动切换，避免公网下死连内网）；
 * - 复用已授权的客户端设备 Bearer 令牌直连 NAS 管理接口；
 * - 读超时 30s，高于后端 AI 问答与流式探测接口的 22s/25s 超时；
 * - 沙盒模式或未配置服务器时返回 failure("sandbox")，由页面无缝回退至虚构演示数据。
 */
internal object AdminApiHelper {
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    // 从应用的主客户端派生：共用连接池，也共用 ServerGate（明文限制、令牌归属、令牌失效回登录页）
    private var owner: TrackFerryApp? = null
    private lateinit var jsonClient: OkHttpClient
    private lateinit var streamClient: OkHttpClient

    @Synchronized
    private fun prepare(app: TrackFerryApp) {
        if (owner === app) return
        val base = app.apiService.okHttpClient()
        jsonClient = base.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build()
        streamClient = jsonClient.newBuilder().readTimeout(0, TimeUnit.SECONDS).build()
        owner = app
    }

    private fun client(app: TrackFerryApp): OkHttpClient {
        prepare(app)
        return jsonClient
    }

    private fun sseClient(app: TrackFerryApp): OkHttpClient {
        prepare(app)
        return streamClient
    }

    /**
     * 消费标准 SSE 事件流（`/api/live`、`/api/logs/stream`）：
     * - 自动附带 Bearer Token，协程取消时立即 cancel 底层 OkHttp Call；
     * - 断线后指数退避（最多 8 秒）自动重连，直至调用方协程退出。
     */
    suspend fun streamSse(
        app: TrackFerryApp?,
        path: String,
        onEvent: suspend (event: String, data: String) -> Unit,
    ) = withContext(Dispatchers.IO) {
        var backoffMs = 1_500L
        val normalizedPath = if (path.startsWith("/")) path else "/$path"
        while (kotlinx.coroutines.currentCoroutineContext().let { kotlinx.coroutines.Job::class.java; true }) {
            val cfg = app?.serverConfig?.value
            val base = activeBaseUrl(app)
            if (cfg == null || cfg.isSandboxMode || base.isBlank() || cfg.deviceToken.isBlank()) return@withContext
            val req = Request.Builder()
                .url("$base$normalizedPath")
                .header("Accept", "text/event-stream")
                .header("Cache-Control", "no-cache")
                .header("X-Requested-With", "trackferry")
                .header("Authorization", "Bearer ${cfg.deviceToken}")
                .get()
                .build()
            val call = sseClient(app).newCall(req)
            try {
                call.execute().use { resp ->
                    if (!resp.isSuccessful) {
                        kotlinx.coroutines.delay(backoffMs)
                        backoffMs = (backoffMs * 2L).coerceAtMost(8_000L)
                        return@use
                    }
                    backoffMs = 1_500L
                    val source = resp.body?.source() ?: return@use
                    var curEvent = "message"
                    val dataBuf = StringBuilder()
                    while (!source.exhausted()) {
                        val line = source.readUtf8Line() ?: break
                        when {
                            line.isEmpty() -> {
                                if (dataBuf.isNotEmpty()) {
                                    val payload = dataBuf.toString().trimEnd('\n')
                                    val evName = curEvent
                                    dataBuf.setLength(0)
                                    curEvent = "message"
                                    onEvent(evName, payload)
                                } else {
                                    curEvent = "message"
                                }
                            }
                            line.startsWith(":") -> Unit
                            line.startsWith("event:") -> curEvent = line.substring(6).trim().ifBlank { "message" }
                            line.startsWith("data:") -> {
                                dataBuf.append(line.substring(5).trimStart()).append('\n')
                            }
                        }
                    }
                }
            } catch (ce: kotlinx.coroutines.CancellationException) {
                call.cancel()
                throw ce
            } catch (_: Throwable) {
                call.cancel()
                kotlinx.coroutines.delay(backoffMs)
                backoffMs = (backoffMs * 2L).coerceAtMost(8_000L)
            }
        }
    }

    fun activeBaseUrl(app: TrackFerryApp?): String {
        if (app == null) return ""
        val cfg = app.serverConfig.value
        if (cfg.isSandboxMode) return ""
        val route = app.routeStatus.value
        if ((route.kind == RouteKind.Lan || route.kind == RouteKind.Wan) && route.activeUrl.startsWith("http")) {
            return route.activeUrl.trimEnd('/')
        }
        return app.activeBaseUrl()
    }

    fun isLive(app: TrackFerryApp?): Boolean {
        val cfg = app?.serverConfig?.value ?: return false
        if (cfg.isSandboxMode) return false
        val base = activeBaseUrl(app)
        return base.isNotBlank() && cfg.deviceToken.isNotBlank()
    }

    /** 响应式在线态判断：订阅 serverConfig 与 routeStatus，防止登录/切服后页面仍锁死沙盒。 */
    @Composable
    fun rememberIsLive(app: TrackFerryApp?): Boolean {
        if (app == null) return false
        val cfg by app.serverConfig.collectAsState()
        val route by app.routeStatus.collectAsState()
        if (cfg.isSandboxMode || cfg.deviceToken.isBlank()) return false
        val activeUrl = when {
            (route.kind == RouteKind.Lan || route.kind == RouteKind.Wan) && route.activeUrl.startsWith("http") -> route.activeUrl
            else -> app.activeBaseUrl()
        }
        return activeUrl.isNotBlank()
    }

    suspend fun requestJson(
        app: TrackFerryApp?,
        method: String,
        path: String,
        body: JSONObject? = null,
        experience: Boolean = false,
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val cfg = app?.serverConfig?.value
            ?: return@withContext Result.failure(IllegalStateException("sandbox"))
        if (cfg.isSandboxMode) return@withContext Result.failure(IllegalStateException("sandbox"))
        val base = activeBaseUrl(app)
        if (base.isBlank()) return@withContext Result.failure(IllegalStateException("no_server"))
        val normalizedPath = if (path.startsWith("/")) path else "/$path"
        runCatching {
            val builder = Request.Builder()
                .url("$base$normalizedPath")
                .header("X-Requested-With", "trackferry")
                .apply {
                    if (experience) header("X-TrackFerry-Experience", "1")
                    if (cfg.deviceToken.isNotBlank()) {
                        header("Authorization", "Bearer ${cfg.deviceToken}")
                    }
                }
            val reqBody = body?.toString()?.toRequestBody(jsonMediaType)
            when (method.uppercase()) {
                "GET" -> builder.get()
                "POST" -> builder.post(reqBody ?: "{}".toRequestBody(jsonMediaType))
                "PUT" -> builder.put(reqBody ?: "{}".toRequestBody(jsonMediaType))
                "PATCH" -> builder.patch(reqBody ?: "{}".toRequestBody(jsonMediaType))
                "DELETE" -> if (reqBody != null) builder.delete(reqBody) else builder.delete()
                else -> error("不支持的 HTTP 方法：$method")
            }
            client(app).newCall(builder.build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty().trim()
                if (!resp.isSuccessful) {
                    val msg = runCatching {
                        val errObj = JSONObject(text)
                        errObj.optString("message").ifBlank { errObj.optString("error") }
                    }.getOrDefault("")
                    error(msg.ifBlank { "请求失败（HTTP ${resp.code}）" })
                }
                when {
                    text.isBlank() -> JSONObject()
                    text.startsWith("[") -> JSONObject().put("items", JSONArray(text))
                    else -> JSONObject(text)
                }
            }
        }
    }

    suspend fun requestBytes(
        app: TrackFerryApp?,
        method: String,
        path: String,
        body: JSONObject? = null,
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        val cfg = app?.serverConfig?.value
            ?: return@withContext Result.failure(IllegalStateException("sandbox"))
        if (cfg.isSandboxMode) return@withContext Result.failure(IllegalStateException("sandbox"))
        val base = activeBaseUrl(app)
        if (base.isBlank()) return@withContext Result.failure(IllegalStateException("no_server"))
        val normalizedPath = if (path.startsWith("/")) path else "/$path"
        runCatching {
            val builder = Request.Builder()
                .url("$base$normalizedPath")
                .header("X-Requested-With", "trackferry")
                .apply {
                    if (cfg.deviceToken.isNotBlank()) {
                        header("Authorization", "Bearer ${cfg.deviceToken}")
                    }
                }
            val reqBody = body?.toString()?.toRequestBody(jsonMediaType)
            when (method.uppercase()) {
                "GET" -> builder.get()
                "POST" -> builder.post(reqBody ?: "{}".toRequestBody(jsonMediaType))
                "PUT" -> builder.put(reqBody ?: "{}".toRequestBody(jsonMediaType))
                else -> error("不支持的 HTTP 方法：$method")
            }
            client(app).newCall(builder.build()).execute().use { resp ->
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                if (!resp.isSuccessful) {
                    val text = bytes.decodeToString().trim()
                    val msg = runCatching {
                        val errObj = JSONObject(text)
                        errObj.optString("message").ifBlank { errObj.optString("error") }
                    }.getOrDefault("")
                    error(msg.ifBlank { "请求失败（HTTP ${resp.code}）" })
                }
                bytes
            }
        }
    }
}

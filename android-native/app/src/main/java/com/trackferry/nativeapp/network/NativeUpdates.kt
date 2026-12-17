package com.trackferry.nativeapp.network

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import com.trackferry.nativeapp.BuildConfig
import com.trackferry.nativeapp.MainActivity
import com.trackferry.nativeapp.R
import com.trackferry.nativeapp.TrackFerryApp
import com.trackferry.nativeapp.core.TfCoreBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

internal class NativeUpdates(private val app: TrackFerryApp, private val scope: CoroutineScope) {
    data class Server(
        val current: String = "",
        val latest: String = "",
        val newer: Boolean = false,
        val notes: String = "",
        val installable: Boolean = false,
        val packaged: Boolean = false,
        val image: String = "",
        val checkedAt: Long = 0,
        val phase: String = "",
        val done: Long = 0,
        val total: Long = 0,
        val error: String = "",
        val failed: String = "",
    )

    data class Asset(
        val version: String = "",
        val phase: String = "",
        val done: Long = 0,
        val total: Long = 0,
        val size: Long = 0,
        val sha256: String = "",
        val signature: String = "",
        val error: String = "",
        val errorCode: String = "",
    )

    data class Status(val server: Server = Server(), val asset: Asset = Asset())
    enum class Phase { Idle, Preparing, Download, Verify, Ready, Permission, Installing, Complete, Failed }
    data class Transfer(
        val phase: Phase = Phase.Idle,
        val version: String = "",
        val done: Long = 0,
        val total: Long = 0,
        val speed: Long = 0,
        val message: String = "",
        val errorCode: String = "",
    )

    private val prefs = app.getSharedPreferences("trackferry_updates", Context.MODE_PRIVATE)
    private val notifications = app.getSystemService(NotificationManager::class.java)
    private val _status = MutableStateFlow(Status())
    val status = _status.asStateFlow()
    private val _transfer = MutableStateFlow(Transfer())
    val transfer = _transfer.asStateFlow()
    private val _required = MutableStateFlow(false)
    val required = _required.asStateFlow()
    private val _sheetRequest = MutableStateFlow(0)
    val sheetRequest = _sheetRequest.asStateFlow()
    private val _serverNotice = MutableStateFlow("")
    val serverNotice = _serverNotice.asStateFlow()
    private var job: Job? = null
    private var serverJob: Job? = null
    private var downloaded: Pair<Asset, File>? = null
    private var activity: MainActivity? = null
    private var confirmInstall: Intent? = null
    private val installVersion = prefs.getString("install_version", "").orEmpty()

    init {
        if (installVersion == BuildConfig.VERSION_NAME) {
            _transfer.value = Transfer(Phase.Complete, installVersion, message = "已更新到 $installVersion")
            prefs.edit().remove("install_version").apply()
        }
    }

    fun open() {
        if (_sheetRequest.value == Int.MAX_VALUE) _sheetRequest.value = 0
        _sheetRequest.value++
    }

    fun onResume(activity: MainActivity) {
        this.activity = activity
        val confirmation = confirmInstall
        if (confirmation != null) {
            confirmInstall = null
            runCatching { activity.startActivity(confirmation) }.onFailure { reportInstall(PackageInstaller.STATUS_FAILURE, null) }
        } else if (transfer.value.phase == Phase.Permission && app.packageManager.canRequestPackageInstalls()) {
            install()
        }
    }

    fun onPause() {
        activity = null
    }

    fun checkProtocol(minimum: Int) {
        _required.value = minimum > CLIENT_PROTOCOL
    }

    fun resetConnection() {
        scope.launch {
            job?.cancel()
            serverJob?.cancel()
            downloaded = null
            confirmInstall = null
            _status.value = Status()
            _required.value = false
            _serverNotice.value = ""
            _sheetRequest.value = 0
            if (transfer.value.phase != Phase.Complete) setTransfer(Transfer())
        }
    }

    fun refresh(checkRemote: Boolean = false) = scope.launch {
        val connection = currentConnection() ?: return@launch
        try {
            if (checkRemote && app.currentMe.value.canSettings) {
                request(connection, "POST", "/update/server/check")
            }
            val status = publishStatus(connection)
            updateIfCached(status.asset)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: IOException) {
            if (checkRemote) _serverNotice.value = "暂时无法检查更新，请稍后重试"
        }
    }

    private suspend fun updateIfCached(asset: Asset) {
        if (job?.isActive == true || !isNewer(asset.version) || !validAsset(asset)) return
        val file = assetFile(asset)
        if (withContext(Dispatchers.IO) { file.exists() && verified(asset, file) }) {
            downloaded = asset to file
            setTransfer(Transfer(Phase.Ready, asset.version, asset.size, asset.size))
        }
    }

    fun start() {
        if (job?.isActive == true) return
        val connection = currentConnection() ?: return
        job = scope.launch {
            var version = _status.value.asset.version
            try {
                setTransfer(Transfer(Phase.Preparing, version))
                request(connection, "POST", "/update/app?$TARGET")
                var state = publishStatus(connection).asset
                val deadline = SystemClock.elapsedRealtime() + 20 * 60 * 1000
                while (state.phase != "ready") {
                    version = state.version
                    if (state.phase == "failed") throw UpdateIssue(
                        state.error.ifBlank { "服务端未能准备安装包" }, state.errorCode,
                    )
                    if (SystemClock.elapsedRealtime() > deadline) throw UpdateIssue("服务端准备安装包超时，请重试")
                    setTransfer(Transfer(Phase.Preparing, version, state.done, state.total))
                    delay(2000)
                    state = publishStatus(connection).asset
                }
                version = state.version
                if (!isNewer(version)) { setTransfer(Transfer()); return@launch }
                if (!validAsset(state) || !TfCoreBridge.verifyRelease(version, SIGNED_PLATFORM, state.sha256, state.signature)) {
                    throw UpdateIssue("安装包校验没通过，请重新下载")
                }
                val file = withContext(Dispatchers.IO) { download(connection, state) }
                downloaded = state to file
                setTransfer(Transfer(Phase.Ready, state.version, state.size, state.size))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: UpdateIssue) {
                setTransfer(Transfer(Phase.Failed, version, message = error.message.orEmpty(), errorCode = error.code))
            } catch (_: IOException) {
                setTransfer(Transfer(Phase.Failed, version, message = "下载中断了，已保存进度"))
            }
        }
    }

    fun install() {
        if (job?.isActive == true) return
        val (asset, file) = downloaded ?: return start()
        if (!app.packageManager.canRequestPackageInstalls()) {
            setTransfer(Transfer(Phase.Permission, asset.version))
            return
        }
        job = scope.launch {
            setTransfer(Transfer(Phase.Verify, asset.version))
            try {
                withContext(Dispatchers.IO) {
                    if (!verified(asset, file)) {
                        file.delete()
                        throw UpdateIssue("安装包校验没通过，已删除，请重新下载")
                    }
                    prefs.edit().putString("install_version", asset.version).apply()
                }
                setTransfer(Transfer(Phase.Installing, asset.version))
                withContext(Dispatchers.IO) { commit(file) }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: UpdateIssue) {
                downloaded = null
                setTransfer(Transfer(Phase.Failed, asset.version, message = error.message.orEmpty()))
            } catch (_: Exception) {
                setTransfer(Transfer(Phase.Ready, asset.version, message = "没能打开系统安装，请重试"))
            }
        }
    }

    fun askPermission(context: Context) {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")))
        }.onFailure { setTransfer(transfer.value.copy(message = "请在系统设置中允许 TrackFerry 安装应用")) }
    }

    fun installServer() {
        if (serverJob?.isActive == true || !app.currentMe.value.canSettings) return
        val connection = currentConnection() ?: return
        val target = _status.value.server.latest
        serverJob = scope.launch {
            try {
                request(connection, "POST", "/update/server/install")
                _serverNotice.value = "正在更新服务端"
                val deadline = SystemClock.elapsedRealtime() + 30 * 60 * 1000
                var missingSince: Long? = null
                var retry = 1000L
                while (SystemClock.elapsedRealtime() < deadline) {
                    val current = try {
                        publishStatus(connection)
                    } catch (_: IOException) {
                        val now = SystemClock.elapsedRealtime()
                        val missing = missingSince ?: now.also { missingSince = it }
                        if (now - missing >= 120_000) break
                        _serverNotice.value = "正在重新连接"
                        delay(retry)
                        retry = (retry * 2).coerceAtMost(10_000L)
                        continue
                    }
                    missingSince = null
                    retry = 1000
                    if (current.server.failed == target) {
                        _serverNotice.value = "新版本没能启动，已自动退回 ${current.server.current}"
                        return@launch
                    }
                    if (current.server.error.isNotEmpty() && current.server.phase.isNotEmpty()) {
                        _serverNotice.value = "服务端更新失败，请查看运行日志"
                        return@launch
                    }
                    if (current.server.current == target && target.isNotEmpty()) {
                        _serverNotice.value = "服务端已更新到 $target" +
                            if (isNewer(current.asset.version)) "，现在可以更新这台设备" else ""
                        updateIfCached(current.asset)
                        return@launch
                    }
                    delay(2000)
                }
                _serverNotice.value = "服务端尚未重新连上，请稍后检查"
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                _serverNotice.value = "暂时无法启动服务端更新，请重试"
            }
        }
    }

    private data class Connection(val server: String, val token: String)

    private fun currentConnection(): Connection? {
        val cfg = app.serverConfig.value
        return Connection(cfg.serverId, cfg.deviceToken).takeIf {
            !cfg.isSandboxMode && it.token.isNotEmpty() && app.activeBaseUrl().isNotEmpty()
        }
    }

    private fun requestBuilder(connection: Connection, path: String): Request.Builder {
        if (connection != currentConnection()) throw UpdateIssue("所连接的服务端已切换")
        return Request.Builder().url("${app.activeBaseUrl().trimEnd('/')}/api/client/v1$path")
            .header("Authorization", "Bearer ${connection.token}")
    }

    private suspend fun request(connection: Connection, method: String, path: String): JSONObject = withContext(Dispatchers.IO) {
        val builder = requestBuilder(connection, path)
        if (method == "POST") builder.post(ByteArray(0).toRequestBody())
        app.apiService.okHttpClient().newCall(builder.build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("更新请求未成功")
            runCatching { JSONObject(response.body?.string().orEmpty()) }
                .getOrElse { throw IOException("服务端更新状态无法读取") }
        }
    }

    private suspend fun publishStatus(connection: Connection): Status {
        val root = request(connection, "GET", "/update?$TARGET")
        val value = parseStatus(root) ?: throw IOException("服务端更新状态无法读取")
        if (connection == currentConnection()) _status.value = value
        return value
    }

    fun receiveStatus(token: String, payload: String) {
        if (token.isBlank() || token != app.serverConfig.value.deviceToken) return
        runCatching { parseStatus(JSONObject(payload)) }.getOrNull()?.let { _status.value = it }
    }

    private fun parseStatus(root: JSONObject): Status? {
        val server = root.optJSONObject("server") ?: return null
        val asset = root.optJSONObject("app") ?: return null
        val install = server.optJSONObject("install")
        return Status(
            Server(
                server.optString("current"), server.optString("latest"), server.optBoolean("newer"),
                server.optString("notes"), server.optBoolean("installable"), server.optBoolean("packaged"),
                server.optString("image"), server.optLong("checked_ms"), install?.optString("phase").orEmpty(),
                install?.optLong("done") ?: 0, install?.optLong("total") ?: 0,
                install?.optString("error").orEmpty().ifEmpty { server.optString("error") }, server.optString("failed"),
            ),
            Asset(
                asset.optString("version"), asset.optString("phase"), asset.optLong("done"), asset.optLong("total"),
                asset.optLong("size"), asset.optString("sha256"), asset.optString("signature"), asset.optString("error"),
                asset.optString("error_code"),
            ),
        )
    }

    private fun verified(asset: Asset, file: File): Boolean =
        file.length() == asset.size && TfCoreBridge.sha256File(file.absolutePath) == asset.sha256 &&
            TfCoreBridge.verifyRelease(asset.version, SIGNED_PLATFORM, asset.sha256, asset.signature)

    private fun assetFile(asset: Asset): File =
        File(File(app.cacheDir, "updates"), "trackferry-${asset.version}-${asset.sha256}.apk")

    private fun validAsset(asset: Asset): Boolean =
        VERSION.matches(asset.version) && SHA.matches(asset.sha256) && asset.size in 1..MAX_APK && asset.signature.isNotEmpty()

    private fun download(connection: Connection, asset: Asset): File {
        val ready = assetFile(asset)
        if (ready.isFile) {
            if (verified(asset, ready)) return ready
            ready.delete()
        }
        val dir = requireNotNull(ready.parentFile).apply { mkdirs() }
        dir.listFiles()?.filter { it.name.startsWith("trackferry-") && !it.name.startsWith(ready.name) }?.forEach(File::delete)
        val partial = File(dir, "${ready.name}.part")
        if (partial.length() > asset.size) partial.delete()
        var offset = partial.length()
        if (dir.usableSpace < asset.size - offset) throw UpdateIssue("这台设备空间不够，还需要约 ${mb(asset.size - offset)}")
        if (offset < asset.size) {
            val etag = "\"${asset.sha256}\""
            val request = requestBuilder(connection, "/update/app/file?$TARGET").header("Accept-Encoding", "identity")
            if (offset > 0) request.header("Range", "bytes=$offset-").header("If-Range", etag)
            app.apiService.okHttpClient().newCall(request.build()).execute().use { response ->
                if (response.header("ETag") != etag) throw IOException("安装包版本已变化")
                val expectedRange = "bytes $offset-${asset.size - 1}/${asset.size}"
                when (response.code) {
                    200 -> offset = 0
                    206 -> if (offset == 0L || response.header("Content-Range") != expectedRange) throw IOException("续传响应不完整")
                    else -> throw IOException("暂时无法下载安装包")
                }
                val stream = response.body?.byteStream() ?: throw IOException("安装包响应为空")
                val start = SystemClock.elapsedRealtime()
                var lastReport = start
                var done = offset
                setTransfer(Transfer(Phase.Download, asset.version, done, asset.size))
                FileOutputStream(partial, offset > 0).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val bytes = stream.read(buffer)
                        if (bytes < 0) break
                        if (connection != currentConnection()) throw UpdateIssue("所连接的服务端已切换")
                        if (bytes > asset.size - done) throw IOException("安装包大小不符")
                        out.write(buffer, 0, bytes)
                        done += bytes
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastReport >= 250) {
                            setTransfer(Transfer(Phase.Download, asset.version, done, asset.size, (done - offset) * 1000 / (now - start)))
                            lastReport = now
                        }
                    }
                }
            }
        }
        if (partial.length() != asset.size) throw IOException("安装包下载不完整")
        setTransfer(Transfer(Phase.Verify, asset.version, asset.size, asset.size))
        if (!verified(asset, partial)) {
            partial.delete()
            throw UpdateIssue("安装包校验没通过，已删除，请重新下载")
        }
        if (!partial.renameTo(ready)) throw IOException("无法保存安装包")
        return ready
    }

    private fun commit(file: File) {
        val installer = app.packageManager.packageInstaller
        val id = installer.createSession(PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName)
            setSize(file.length())
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        })
        try {
            installer.openSession(id).use { session ->
                session.openWrite("trackferry.apk", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out, 64 * 1024) }
                    session.fsync(out)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val callback = PendingIntent.getBroadcast(app, id, Intent(app, NativeUpdateInstallResult::class.java), flags)
                session.commit(callback.intentSender)
            }
        } catch (error: Exception) {
            runCatching { installer.abandonSession(id) }
            throw error
        }
    }

    fun reportInstall(status: Int, confirmation: Intent?) {
        val version = transfer.value.version
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val foreground = activity
                if (confirmation != null && foreground != null) {
                    runCatching { foreground.startActivity(confirmation) }
                        .onFailure { setTransfer(Transfer(Phase.Ready, version, message = "没能打开系统安装，请重试")) }
                } else if (confirmation != null) {
                    confirmInstall = confirmation
                    notifyTransfer(Transfer(Phase.Ready, version, message = "点击确认安装"))
                } else setTransfer(Transfer(Phase.Ready, version, message = "没能打开系统安装，请重试"))
            }
            PackageInstaller.STATUS_SUCCESS -> setTransfer(Transfer(Phase.Complete, version, message = "已更新到 $version"))
            PackageInstaller.STATUS_FAILURE_ABORTED -> setTransfer(Transfer(Phase.Ready, version, message = "已取消安装，新版本留着随时可以装"))
            PackageInstaller.STATUS_FAILURE_STORAGE -> setTransfer(Transfer(Phase.Ready, version, message = "这台设备空间不够"))
            else -> setTransfer(Transfer(Phase.Ready, version, message = "系统未能安装新版，请重试"))
        }
    }

    private fun setTransfer(value: Transfer) {
        _transfer.value = value
        notifyTransfer(value)
    }

    private fun notifyTransfer(value: Transfer) {
        if (value.phase !in setOf(Phase.Preparing, Phase.Download, Phase.Verify, Phase.Ready)) {
            notifications.cancel(NOTIFICATION)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        notifications.createNotificationChannel(NotificationChannel(CHANNEL, "版本更新", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(app, NOTIFICATION, Intent(app, MainActivity::class.java)
            .setAction(OPEN_ACTION).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val text = if (value.phase == Phase.Ready) value.message.ifBlank { "新版本已就绪，点击安装" } else transferText(value)
        val notification = Notification.Builder(app, CHANNEL)
            .setSmallIcon(R.drawable.trackferry_icon).setContentTitle("TrackFerry 更新")
            .setContentText(text).setContentIntent(open).setOnlyAlertOnce(true)
            .setOngoing(value.phase != Phase.Ready).setAutoCancel(value.phase == Phase.Ready)
        if (value.phase != Phase.Ready) notification.setProgress(100, if (value.total > 0) (value.done * 100 / value.total).toInt() else 0, value.total == 0L)
        notifications.notify(NOTIFICATION, notification.build())
    }

    private class UpdateIssue(message: String, val code: String = "") : IOException(message)

    companion object {
        const val CLIENT_PROTOCOL = 1
        const val TARGET = "platform=android&arch=universal"
        const val OPEN_ACTION = "com.trackferry.nativeapp.OPEN_UPDATE"
        private const val SIGNED_PLATFORM = "android-app/universal"
        private const val CHANNEL = "trackferry_updates"
        private const val NOTIFICATION = 1200
        private const val MAX_APK = 80L * 1024 * 1024
        private val VERSION = Regex("""\d{1,2}\.\d{1,2}\.\d{1,2}""")
        private val SHA = Regex("[a-f0-9]{64}")

        fun isNewer(version: String, current: String = BuildConfig.VERSION_NAME): Boolean {
            fun code(value: String): Int? = value.takeIf(VERSION::matches)?.split('.')?.fold(0) { sum, part -> sum * 100 + part.toInt() }
            return (code(version) ?: return false) > (code(current) ?: return false)
        }

        fun mb(bytes: Long): String = "${(bytes * 10 / (1024 * 1024)) / 10.0} MB"

        fun transferText(transfer: Transfer): String = transfer.message.ifBlank {
            when (transfer.phase) {
                Phase.Preparing -> "服务端正在准备安装包…"
                Phase.Download -> "正在下载 ${mb(transfer.done)} / ${mb(transfer.total)}" +
                    if (transfer.speed > 0) " · ${transfer.speed / 1024} KB/s" else ""
                Phase.Verify -> "正在核对安装包"
                Phase.Permission -> "请允许 TrackFerry 安装未知应用"
                Phase.Installing -> "请在系统窗口里点「更新」"
                Phase.Ready -> "新版本已就绪"
                Phase.Complete -> "已更新到 ${transfer.version}"
                else -> ""
            }
        }
    }
}

class NativeUpdateInstallResult : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val updates = (context.applicationContext as? TrackFerryApp)?.nativeUpdates ?: return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        @Suppress("DEPRECATION")
        val confirmation = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        updates.reportInstall(status, confirmation)
    }
}

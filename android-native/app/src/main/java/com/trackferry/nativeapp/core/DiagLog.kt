package com.trackferry.nativeapp.core

import android.content.Context
import android.os.Build
import com.trackferry.nativeapp.BuildConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * 本机诊断日志：报错、闪退、播放失败、网络失败、页面切换都记在这里，
 * 「更多 → 诊断日志」里能看、能导出成文件或直接分享文件给开发者。
 *
 * - 只存在本机（files/diag），不会自动上传；
 * - 写入前去掉令牌、密码、签名这类敏感参数；
 * - 文件超过 2 MB 轮换一次，最多留两份。
 */
object DiagLog {
    enum class Level(val mark: String) { Info("I"), Warn("W"), Error("E"), Crash("CRASH") }

    data class Entry(val at: Long, val level: Level, val tag: String, val message: String)

    private const val RING = 400
    private const val MAX_FILE_BYTES = 2 * 1024 * 1024L

    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "diag-log").apply { isDaemon = true } }
    private val ring = ArrayDeque<Entry>()
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries

    /** 上一次闪退的记录（启动时读出来），没有就是 null。 */
    private val _lastCrash = MutableStateFlow<String?>(null)
    val lastCrash: StateFlow<String?> = _lastCrash

    private var dir: File? = null
    private var cacheDir: File? = null
    private val clocks = ThreadLocal.withInitial { SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US) }
    private val clock get() = clocks.get()!!

    fun init(context: Context) {
        val d = File(context.filesDir, "diag").apply { mkdirs() }
        dir = d
        cacheDir = context.cacheDir
        File(d, "crash.txt").takeIf { it.exists() }?.let { _lastCrash.value = runCatching { it.readText() }.getOrNull() }
        // 把上次留下的日志尾部读回内存，打开页面就能看到闪退前发生了什么
        runCatching {
            File(d, "log.txt").takeIf { it.exists() }?.readLines()?.takeLast(RING)?.forEach { line ->
                parseLine(line)?.let { ring.addLast(it) }
            }
            _entries.value = ring.toList()
        }
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching { recordCrash(thread, error) }
            previous?.uncaughtException(thread, error)
        }
        i("启动", "TrackFerry ${BuildConfig.VERSION_NAME} · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    }

    fun i(tag: String, message: String) = add(Level.Info, tag, message)
    fun w(tag: String, message: String, error: Throwable? = null) = add(Level.Warn, tag, withCause(message, error))
    fun e(tag: String, message: String, error: Throwable? = null) = add(Level.Error, tag, withCause(message, error))

    private fun withCause(message: String, error: Throwable?): String =
        if (error == null) message else "$message\n${stackOf(error).lines().take(12).joinToString("\n")}"

    private fun add(level: Level, tag: String, raw: String) {
        val entry = Entry(System.currentTimeMillis(), level, tag, redact(raw))
        synchronized(ring) {
            ring.addLast(entry)
            while (ring.size > RING) ring.removeFirst()
            _entries.value = ring.toList()
        }
        val line = format(entry)
        writer.execute { append(line) }
    }

    private fun recordCrash(thread: Thread, error: Throwable) {
        val text = buildString {
            append("时间：").append(clock.format(Date())).append('\n')
            append("线程：").append(thread.name).append('\n')
            append("版本：").append(BuildConfig.VERSION_NAME).append(" · ")
            append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append(" · Android ").append(Build.VERSION.RELEASE).append('\n')
            append(redact(stackOf(error)))
        }
        val d = dir ?: return
        // 进程马上要结束，这里同步写，不走后台线程
        File(d, "crash.txt").writeText(text)
        append(format(Entry(System.currentTimeMillis(), Level.Crash, "闪退", text.lines().take(6).joinToString(" | "))))
    }

    @Synchronized
    private fun append(line: String) {
        val d = dir ?: return
        runCatching {
            val f = File(d, "log.txt")
            if (f.length() > MAX_FILE_BYTES) {
                f.renameTo(File(d, "log.1.txt"))
            }
            f.appendText(line + "\n")
        }
    }

    private fun format(e: Entry): String =
        "${clock.format(Date(e.at))} ${e.level.mark} [${e.tag}] ${e.message.replace("\n", "\n    ")}"

    private val lineRe = Regex("""^(\d\d-\d\d \d\d:\d\d:\d\d\.\d{3}) (I|W|E|CRASH) \[([^\]]*)] (.*)$""")

    private fun parseLine(line: String): Entry? {
        val m = lineRe.find(line) ?: return null
        val at = runCatching { clock.parse(m.groupValues[1])?.time }.getOrNull() ?: 0L
        val level = Level.entries.firstOrNull { it.mark == m.groupValues[2] } ?: Level.Info
        return Entry(at, level, m.groupValues[3], m.groupValues[4])
    }

    fun timeOf(e: Entry): String = clock.format(Date(e.at))

    /** 发给开发者的完整文本：设备信息 + 上次闪退 + 全部日志文件 + 本进程系统日志尾部。 */
    fun exportText(extra: String = ""): String = buildString {
        append("TrackFerry 诊断日志\n")
        append("版本 ").append(BuildConfig.VERSION_NAME).append(" · ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
        append(" · Android ").append(Build.VERSION.RELEASE).append(" (API ").append(Build.VERSION.SDK_INT).append(")\n")
        if (extra.isNotBlank()) append(extra.trim()).append('\n')
        _lastCrash.value?.let { append("\n===== 上次闪退 =====\n").append(it).append('\n') }
        val d = dir
        if (d != null) {
            append("\n===== 日志 =====\n")
            val files = writer.submit<String> {
                listOf("log.1.txt", "log.txt").joinToString("") { name ->
                    runCatching { File(d, name).readText() }.getOrDefault("")
                }
            }
            append(files.get())
        }
        append("\n===== 系统日志（本应用） =====\n")
        append(redact(ownLogcat()))
    }

    private fun ownLogcat(): String = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-t", "5000", "--pid=${android.os.Process.myPid()}")
            .redirectErrorStream(true).start()
        p.inputStream.bufferedReader().use { it.readText() }
    }.getOrElse { "读取失败：${it.message}" }

    /** 导出文件的建议文件名。 */
    fun exportFileName(): String =
        "trackferry-diag-${SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())}.txt"

    /** 把完整日志写成缓存里的一个文件（分享用），返回这个文件。 */
    fun exportToCacheFile(extra: String): File? {
        val base = cacheDir ?: return null
        val out = File(base, "diag-export").apply { mkdirs() }
        out.listFiles()?.forEach { it.delete() }
        return File(out, exportFileName()).also { it.writeText(exportText(extra)) }
    }

    fun clear() {
        synchronized(ring) {
            ring.clear()
            _entries.value = emptyList()
        }
        _lastCrash.value = null
        writer.execute {
            dir?.let { d -> listOf("log.txt", "log.1.txt", "crash.txt").forEach { File(d, it).delete() } }
        }
        runCatching { ProcessBuilder("logcat", "-c").start() }
    }

    private fun stackOf(t: Throwable): String = StringWriter().also { t.printStackTrace(PrintWriter(it)) }.toString()

    private val secretRe = Regex(
        """(?i)((?:access_?token|token|password|passwd|pwd|secret|sign|signature|auth|key|serviceToken|ssecurity|cookie)[=:]\s*)[^&\s"',;]+""",
    )
    private val bearerRe = Regex("""(?i)(Bearer\s+)[A-Za-z0-9._\-+/=]+""")

    /** 去掉令牌、密码、签名之类的值，保留参数名方便排查。 */
    fun redact(text: String): String =
        bearerRe.replace(secretRe.replace(text) { it.groupValues[1] + "***" }) { it.groupValues[1] + "***" }
}

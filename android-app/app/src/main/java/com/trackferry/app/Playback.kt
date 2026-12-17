package com.trackferry.app

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/**
 * 锁屏、通知栏、耳机线控上的播放控制。
 *
 * 系统 WebView 不会把页面里的 `navigator.mediaSession` 交给手机——锁屏和通知栏什么都看不到。
 * 所以页面通过 `TrackFerryApp.media(json)` 把「在放什么、放没放」告诉这里，由这里开一个
 * 系统的 MediaSession；锁屏上的按键再经 `window.__trackferryMedia` 原样交还页面，
 * 换歌、暂停仍是页面自己决定，两边不会各放各的。
 *
 * 放着的时候（含两首歌之间的缓冲）拿住 CPU 和 Wi-Fi：熄屏后手机会让 CPU 睡下、Wi-Fi 省电，
 * 一首放完，下一首就因为取不到音频而停在那里。暂停了就立刻放手，不白耗电。
 */
object Playback {
    var session: MediaSession? = null
        private set
    var title = ""; private set
    var artist = ""; private set
    var art: Bitmap? = null; private set
    /** 页面要它放（含缓冲中）。 */
    var playing = false; private set
    /** 有歌在队列里；没有就不该挂通知。 */
    var loaded = false; private set

    /** 状态变了，通知栏要跟着换。由前台服务挂上。 */
    var changed: (() -> Unit)? = null
    /** 开始放了而服务还没起来：由页面那一层去拉起，像别的音乐应用一样通知栏里一直有卡片。 */
    var wanted: (() -> Unit)? = null
    /** 网页切换主题时同步状态栏与窗口底色。 */
    var onTheme: ((light: Boolean, bg: String) -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private var web: WebView? = null
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null
    private var cover = ""

    /** 头一次进页面时调用；同一个进程里只建一次会话。 */
    @SuppressLint("JavascriptInterface")
    fun attach(context: Context, view: WebView) {
        web = view
        view.addJavascriptInterface(Bridge(), "TrackFerryApp")
        if (session != null) return
        val app = context.applicationContext
        cpu = (app.getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "trackferry:playing").apply { setReferenceCounted(false) }
        @Suppress("DEPRECATION") // ExoPlayer 也是这么拿的：放网络音频时不让 Wi-Fi 进省电
        wifi = (app.getSystemService(Context.WIFI_SERVICE) as WifiManager)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "trackferry:playing").apply { setReferenceCounted(false) }
        session = MediaSession(app, "TrackFerry").apply {
            @Suppress("DEPRECATION")
            setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = send("play")
                override fun onPause() = send("pause")
                override fun onStop() = send("stop")
                override fun onSkipToNext() = send("next")
                override fun onSkipToPrevious() = send("previous")
                override fun onSeekTo(pos: Long) = send("seek", pos)
            })
        }
    }

    /** 页面走了（应用被关）：放开锁，收起会话。 */
    fun detach(view: WebView) {
        if (web !== view) return
        web = null
        hold(false)
        session?.run { isActive = false; release() }
        session = null
        loaded = false; playing = false
        changed?.invoke()
    }

    /** 把锁屏上按下的键交给页面。 */
    fun send(cmd: String, arg: Long? = null) {
        main.post {
            web?.evaluateJavascript("window.__trackferryMedia&&window.__trackferryMedia('$cmd'${if (arg != null) ",$arg" else ""})", null)
        }
    }

    private fun hold(on: Boolean) {
        try {
            if (on) { if (cpu?.isHeld != true) cpu?.acquire(); if (wifi?.isHeld != true) wifi?.acquire() }
            else { if (cpu?.isHeld == true) cpu?.release(); if (wifi?.isHeld == true) wifi?.release() }
        } catch (_: RuntimeException) { /* 锁本身出错不该影响播放 */ }
    }

    private fun update(j: JSONObject) {
        val s = session ?: return
        if (!j.has("title")) {
            loaded = false; playing = false
            hold(false)
            s.setPlaybackState(PlaybackState.Builder().setState(PlaybackState.STATE_STOPPED, 0, 0f).build())
            s.isActive = false
            changed?.invoke()
            return
        }
        val newTitle = j.optString("title"); val newArtist = j.optString("artist")
        val waiting = j.optBoolean("waiting")
        playing = j.optBoolean("playing")
        loaded = true
        hold(playing)
        val songChanged = newTitle != title || newArtist != artist
        title = newTitle; artist = newArtist
        val url = j.optString("cover")
        if (url != cover) { cover = url; art = null; if (url.isNotEmpty()) fetch(url) }
        if (songChanged || !s.isActive) meta(j.optString("album"), j.optLong("duration"))
        else if (j.optLong("duration") > 0) meta(j.optString("album"), j.optLong("duration"))
        val state = when { !playing -> PlaybackState.STATE_PAUSED; waiting -> PlaybackState.STATE_BUFFERING; else -> PlaybackState.STATE_PLAYING }
        s.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_STOP
                )
                .setState(state, j.optLong("position"), if (state == PlaybackState.STATE_PLAYING) 1f else 0f, SystemClock.elapsedRealtime())
                .build()
        )
        s.isActive = true
        changed?.invoke() ?: run { if (playing) wanted?.invoke() }
    }

    private var album = ""; private var duration = 0L
    private fun meta(album: String, duration: Long) {
        this.album = album; this.duration = duration
        session?.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, duration)
                .apply { art?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
                .build()
        )
    }

    /** 封面要带上页面的登录 cookie 才取得到。取不到就不放图，锁屏照样能控制。 */
    private fun fetch(url: String) {
        thread(name = "trackferry-cover") {
            val bmp = try {
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                CookieManager.getInstance().getCookie(url)?.let { c.setRequestProperty("Cookie", it) }
                try {
                    if (c.responseCode != 200) null
                    else c.inputStream.use { BitmapFactory.decodeStream(it) }?.let { b ->
                        val side = 512
                        if (b.width <= side && b.height <= side) b
                        else Bitmap.createScaledBitmap(b, side, side * b.height / b.width.coerceAtLeast(1), true)
                    }
                } finally { c.disconnect() }
            } catch (_: Exception) { null }
            main.post {
                if (url != cover || bmp == null) return@post
                art = bmp
                meta(album, duration)
                changed?.invoke()
            }
        }
    }

    private class Bridge {
        @JavascriptInterface
        fun media(json: String) {
            val j = try { JSONObject(json) } catch (_: Exception) { return }
            main.post { update(j) }
        }

        @JavascriptInterface
        fun setTheme(light: Boolean, bg: String) {
            main.post { onTheme?.invoke(light, bg) }
        }
    }
}

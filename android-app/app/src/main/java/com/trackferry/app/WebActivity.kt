package com.trackferry.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.ValueCallback
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowInsetsControllerCompat

/**
 * 网页那一层，没有任何工具栏：地址栏、刷新按钮、标题条一概没有，剩下的只有页面本身。
 *
 * 引擎是系统里的 Chrome WebView —— 与主屏上的 PWA 同一个内核。但 WebView 不会把页面的
 * `navigator.mediaSession` 交给系统，锁屏与通知栏的播放控制由 [Playback] 这座桥补上。
 *
 * 出事时自己恢复，不留黑屏：
 * - 连不上服务器（不在家、NAS 重启中、反向代理 502）：盖一层说明，网络一回来、或每隔一会儿
 *   自动重试，也能手动重试或换地址；
 * - 系统为了省内存杀掉网页的渲染进程：重建网页、重新载入，而不是整个应用闪退。
 */
class WebActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_BASE = "base"

        /** 与网页的底色一致，启动和重建时不先闪一下黑。 */
        private val PAGE = Color.rgb(0x0d, 0x14, 0x17)
        private const val RETRY_MS = 8_000L

    }

    private lateinit var root: FrameLayout
    private lateinit var web: WebView
    private lateinit var down: View
    private lateinit var downText: TextView
    private var base: String = ""
    private var failed = false
    private var recovering = false
    private var started = false
    private val main = Handler(Looper.getMainLooper())
    private var net: ConnectivityManager.NetworkCallback? = null
    private val retry = Runnable { if (failed && started) load() }
    private var pickedFile: ValueCallback<Array<Uri>>? = null
    private val chooseImage = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        finishFileChoice(uri)
    }

    private fun finishFileChoice(uri: Uri? = null) {
        val choice = pickedFile
        pickedFile = null
        choice?.onReceiveValue(uri?.let { arrayOf(it) })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        base = intent.getStringExtra(EXTRA_BASE) ?: Server.get(this) ?: run {
            startActivity(Intent(this, ConnectActivity::class.java))
            finish()
            return
        }
        window.decorView.setBackgroundColor(PAGE)

        // 铺满整个窗口，不额外留边：页面的排版按自己的视口算，
        // 从哪里开始、底部留多少，交给 CSS 决定。
        root = FrameLayout(this).apply { setBackgroundColor(PAGE) }
        web = makeWeb()
        root.addView(web, FrameLayout.LayoutParams(-1, -1))
        down = makeDown()
        root.addView(down, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)

        // 锁屏、通知栏的播放控制由应用自己出，页面经这座桥告诉它在放什么。
        Playback.attach(this, web)
        Playback.wanted = { KeepAliveService.start(this) }
        Playback.onTheme = { light, bg -> applySystemTheme(light, bg) }
        watchNetwork()
        load()

        // 返回键先退网页历史，退到底才离开应用。
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (!failed && web.canGoBack()) web.goBack() else finish()
            }
        })
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun makeWeb() = WebView(this).apply {
        setBackgroundColor(PAGE)
        // 页面自己滚，整页再拉出一道系统的回弹光晕不像应用。
        overScrollMode = View.OVER_SCROLL_NEVER
        settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            @Suppress("DEPRECATION") databaseEnabled = true
            // 自己家的页面要能直接起播，不必先点一下。
            mediaPlaybackRequiresUserGesture = false
            cacheMode = WebSettings.LOAD_DEFAULT
            useWideViewPort = true
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
            // 屏幕外的部分也先画好：只有一个页面的应用，多占一点内存换滚动不白边。
            offscreenPreRaster = true
        }
        // 放着歌切到后台时，系统挑进程杀的时候别先挑网页的渲染进程。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
        }
        webViewClient = object : WebViewClient() {
            // 站内的跳转由页面自己接管；外站链接仍在本窗口打开，避免跳出应用。
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val url = request.url.toString()
                return !url.startsWith("http://") && !url.startsWith("https://")
            }

            // 毛玻璃照网页一样留着：网页认出是在应用里（TrackFerryApp），自己把模糊半径放轻、
            // 不开水波折射，见 web/src/flat.ts。
            override fun onPageFinished(view: WebView, url: String) {
                if (view !== web || failed) return
                down.visibility = View.GONE
                // 从出错页恢复过来的，别让返回键退回到那张出错页。
                if (recovering) { recovering = false; view.clearHistory() }
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (view === web && request.isForMainFrame) fail()
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                // NAS 重启、反向代理后面的服务还没起来时是 502/503/504。
                if (view === web && request.isForMainFrame && response.statusCode >= 500) fail()
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view === web) rebuild()
                return true // 自己处理了，别让整个应用跟着退出
            }
        }
        webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                val origin = view.url?.let(Uri::parse)
                val server = Server.page(base)
                if (origin == null || origin.scheme != server.scheme || origin.authority != server.authority ||
                    params.mode != FileChooserParams.MODE_OPEN || params.acceptTypes.none { it.startsWith("image/") }) return false
                finishFileChoice()
                pickedFile = callback
                try {
                    chooseImage.launch(arrayOf("image/jpeg", "image/png", "image/webp", "image/gif"))
                } catch (_: RuntimeException) {
                    finishFileChoice()
                }
                return true
            }
        }
    }

    private fun makeDown(): View {
        val d = resources.displayMetrics.density
        val ink = Color.rgb(0xf6, 0xf3, 0xec)
        downText = TextView(this).apply {
            setTextColor(ink); textSize = 16f; gravity = Gravity.CENTER
            setLineSpacing(0f, 1.35f)
        }
        fun button(text: Int, solid: Boolean, click: () -> Unit) = Button(this).apply {
            setText(text); isAllCaps = false; textSize = 15f; stateListAnimator = null
            minWidth = (132 * d).toInt(); minHeight = (44 * d).toInt()
            setTextColor(if (solid) PAGE else ink)
            background = GradientDrawable().apply {
                cornerRadius = 22 * d
                if (solid) setColor(ink) else setStroke((1 * d).toInt().coerceAtLeast(1), Color.argb(70, 0xf6, 0xf3, 0xec))
            }
            setOnClickListener { click() }
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(PAGE)
            val pad = (28 * d).toInt()
            setPadding(pad, pad, pad, pad)
            isClickable = true // 盖住下面的出错页，不让点穿
            visibility = View.GONE
            addView(downText)
            addView(button(R.string.down_retry, true) { load() }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (20 * d).toInt() })
            addView(button(R.string.connect_change, false) {
                Server.clear(this@WebActivity)
                startActivity(Intent(this@WebActivity, ConnectActivity::class.java))
                finish()
            }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (12 * d).toInt() })
        }
    }

    private fun load() {
        main.removeCallbacks(retry)
        recovering = recovering || failed
        failed = false
        downText.text = getString(R.string.down_trying)
        web.loadUrl(Server.page(base).toString())
    }

    private fun fail() {
        if (failed) return
        failed = true
        downText.text = getString(R.string.down_title, Server.page(base).authority ?: base)
        down.visibility = View.VISIBLE
        main.removeCallbacks(retry)
        main.postDelayed(retry, RETRY_MS)
    }

    /** 渲染进程没了：这个 WebView 不能再用，换一个新的重新载入。 */
    private fun rebuild() {
        finishFileChoice()
        val old = web
        Playback.detach(old)
        root.removeView(old)
        old.destroy()
        web = makeWeb()
        root.addView(web, 0, FrameLayout.LayoutParams(-1, -1))
        Playback.attach(this, web)
        load()
    }

    /** 网络回来（换了 Wi-Fi、回到家）就立刻再试，不等下一轮。 */
    private fun watchNetwork() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { main.post { if (failed && started) load() } }
        }
        try {
            cm.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb)
            net = cb
        } catch (_: RuntimeException) { /* 拿不到就只靠定时重试 */ }
    }

    /** 已经开着时再被叫起来（singleTask）：带了别的地址就换过去，否则保持原样。 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val next = intent.getStringExtra(EXTRA_BASE) ?: return
        if (next != base) { base = next; recovering = true; load() }
    }

    override fun onStart() {
        super.onStart()
        started = true
        if (failed) load()
        // 回到前台、又没在放：不需要保活，也不必挂着卡片。放着的就留着，和别的音乐应用一样。
        if (!Playback.playing) KeepAliveService.stop(this)
    }

    override fun onStop() {
        started = false
        main.removeCallbacks(retry)
        // 有歌（放着或暂停）就交给前台服务：否则手机会在几十秒后断掉声音，锁屏上也没处继续。
        // 什么都没放就不挂通知，系统要回收也无所谓，回来时页面自己重新载入。
        if (Playback.loaded) KeepAliveService.start(this)
        super.onStop()
    }

    /** 按网页当前主题同步窗口底色、状态栏与导航栏图标深浅。 */
    private fun applySystemTheme(light: Boolean, bg: String) {
        val color = runCatching { Color.parseColor(bg) }.getOrDefault(PAGE)
        window.decorView.setBackgroundColor(color)
        if (::root.isInitialized) root.setBackgroundColor(color)
        if (::web.isInitialized) web.setBackgroundColor(color)
        @Suppress("DEPRECATION")
        window.statusBarColor = color
        @Suppress("DEPRECATION")
        window.navigationBarColor = color
        WindowInsetsControllerCompat(window, window.decorView).apply {
            isAppearanceLightStatusBars = light
            isAppearanceLightNavigationBars = light
        }
    }

    override fun onDestroy() {
        finishFileChoice()
        main.removeCallbacksAndMessages(null)
        net?.let { cb -> runCatching { (getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).unregisterNetworkCallback(cb) } }
        if (::web.isInitialized) Playback.detach(web)
        Playback.wanted = null
        Playback.onTheme = null
        KeepAliveService.stop(this)
        if (::web.isInitialized) web.destroy()
        super.onDestroy()
    }
}

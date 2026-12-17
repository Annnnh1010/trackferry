package com.trackferry.nativeapp

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.ui.Modifier
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.trackferry.nativeapp.design.DesignTokens
import com.trackferry.nativeapp.design.TrackFerryTheme
import com.trackferry.nativeapp.ui.ConnectScreen
import com.trackferry.nativeapp.ui.TrackFerryRoot
import com.trackferry.nativeapp.ui.AppUpdateSheetHost
import com.trackferry.nativeapp.ui.RequiredUpdatePage
import com.trackferry.nativeapp.network.NativeUpdates
import com.trackferry.nativeapp.core.TfCoreBridge
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    private val isForegroundState = mutableStateOf(true)
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { /* 授权或拒绝均静默处理，不阻断播放 */ }

    override fun attachBaseContext(newBase: Context) {
        val wrapped = runCatching {
            val metrics = newBase.resources.displayMetrics
            val config = Configuration(newBase.resources.configuration)
            if (metrics.density > 0f && metrics.widthPixels > 0) {
                val logicalWidthDp = metrics.widthPixels / metrics.density
                if (logicalWidthDp in 280f..411.5f) {
                    config.densityDpi = (metrics.widthPixels * 160f / 412f).roundToInt().coerceAtLeast(160)
                }
            }
            config.fontScale = config.fontScale.coerceIn(0.95f, 1.05f)
            newBase.createConfigurationContext(config)
        }.getOrDefault(newBase)
        super.attachBaseContext(wrapped)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        runCatching {
            enableEdgeToEdge(
                statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
                navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            )
        }

        val app = application as TrackFerryApp
        if (!TfCoreBridge.hasCompatiblePolicyContract && !TfCoreBridge.isJvmTest) {
            setContent {
                TrackFerryTheme(preset = app.resolveThemePreset(isSystemInDarkTheme())) {
                    androidx.compose.material3.Text(
                        text = "TrackFerry 核心组件无法加载，请重新安装完整安装包。",
                        modifier = Modifier.systemBarsPadding().padding(DesignTokens.Layout.gutterDp),
                    )
                }
            }
            return
        }
        if (intent.action == NativeUpdates.OPEN_ACTION) app.nativeUpdates.open()
        if (intent.action == "com.trackferry.nativeapp.OPEN_EXPERIENCE") app.openExperience()
        requestNotificationPermissionOnceIfNeeded()
        lifecycle.addObserver(
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_RESUME -> {
                        isForegroundState.value = true
                        app.playbackController.setForeground(true)
                        app.setForeground(true)
                        app.nativeUpdates.onResume(this)
                    }
                    Lifecycle.Event.ON_PAUSE -> {
                        isForegroundState.value = false
                        app.playbackController.setForeground(false)
                        app.setForeground(false)
                        app.nativeUpdates.onPause()
                    }
                    else -> Unit
                }
            }
        )

        setContent {
            val preset by app.themePreset.collectAsState()
            val palette = DesignTokens.paletteFor(preset)
            LaunchedEffect(palette.isDark) {
                WindowInsetsControllerCompat(window, window.decorView).apply {
                    isAppearanceLightStatusBars = !palette.isDark
                    isAppearanceLightNavigationBars = !palette.isDark
                }
            }

            val config by app.serverConfig.collectAsState()
            val identity by app.currentMe.collectAsState()
            val forceUpdate by app.nativeUpdates.required.collectAsState()
            val updateSheetRequest by app.nativeUpdates.sheetRequest.collectAsState()
            if (forceUpdate && config.deviceToken.isNotBlank()) {
                TrackFerryTheme(preset = app.resolveThemePreset(isSystemInDarkTheme())) { RequiredUpdatePage(app) }
            } else if (!config.isSandboxMode && config.deviceToken.isNotBlank() && identity.userId == 0L) {
                TrackFerryTheme(preset = app.resolveThemePreset(isSystemInDarkTheme())) { com.trackferry.nativeapp.ui.IdentityGate(app) }
            } else if (config.isSandboxMode || config.deviceToken.isNotBlank()) {
                androidx.compose.runtime.key(identity.serverId, identity.userId, identity.experienceMode, config.deviceToken) {
                    TrackFerryRoot(app = app, isForeground = isForegroundState.value)
                }
            } else {
                // 没登录时不进主界面，也不拿虚构数据顶替
                TrackFerryTheme(preset = app.resolveThemePreset(isSystemInDarkTheme())) {
                    ConnectScreen(app)
                }
            }
            if (config.deviceToken.isNotBlank()) {
                TrackFerryTheme(preset = app.resolveThemePreset(isSystemInDarkTheme())) {
                    AppUpdateSheetHost(app, updateSheetRequest, forceUpdate)
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == NativeUpdates.OPEN_ACTION) (application as TrackFerryApp).nativeUpdates.open()
        if (intent.action == "com.trackferry.nativeapp.OPEN_EXPERIENCE") (application as TrackFerryApp).openExperience()
    }

    /** Android 13+ 首次启动礼貌申请通知权限，确保后台播放通知栏与锁屏播控控件正常显示。 */
    private fun requestNotificationPermissionOnceIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.POST_NOTIFICATIONS,
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return
        val prefs = getSharedPreferences("trackferry_ui_flags", Context.MODE_PRIVATE)
        if (prefs.getBoolean("asked_post_notifications", false)) return
        prefs.edit().putBoolean("asked_post_notifications", true).apply()
        runCatching {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

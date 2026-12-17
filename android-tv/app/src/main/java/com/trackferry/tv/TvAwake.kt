package com.trackferry.tv

import android.content.Context
import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.media3.common.Player
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * 放歌时不进屏保。默认开：电视放着歌跳出屏保，歌词和封面就都看不到了。
 * 只管「在放」的时候；暂停了照系统的时间进屏保、熄屏，不白点着屏幕。
 */
internal object ScreenSettings {
    private val on = MutableStateFlow(true)
    val awake: StateFlow<Boolean> = on

    fun load(context: Context) { on.value = context.getSharedPreferences("screen", Context.MODE_PRIVATE).getBoolean("awake", true) }

    fun choose(context: Context, awake: Boolean) {
        on.value = awake
        context.getSharedPreferences("screen", Context.MODE_PRIVATE).edit().putBoolean("awake", awake).apply()
    }
}

/** 整个应用里（曲库、搜索、播放页都算）只要在放，就让窗口保持常亮。 */
@Composable
internal fun KeepAwakeWhilePlaying(player: Player?) {
    val activity = LocalActivity.current ?: return
    val awake by ScreenSettings.awake.collectAsState()
    var playing by remember(player) { mutableStateOf(player?.isPlaying == true) }
    DisposableEffect(player) {
        val listener = object : Player.Listener { override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying } }
        player?.addListener(listener)
        playing = player?.isPlaying == true
        onDispose { player?.removeListener(listener) }
    }
    DisposableEffect(activity, awake, playing) {
        if (awake && playing) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }
}

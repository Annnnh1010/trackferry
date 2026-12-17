package com.trackferry.nativeapp.player

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.audio.AudioSink
import com.trackferry.nativeapp.core.DiagLog

/**
 * 音频链路诊断：排查「开均衡器后声音炸、刺啦、忽大忽小」这类问题用。
 *
 * - [report] 拍一张完整快照：输出设备、系统混音参数、空间音频、手机上所有系统音效、
 *   播放器实际建出来的 AudioTrack、均衡器每个效果的控制权和参数；
 * - [analytics] 挂在播放器上，AudioTrack 新建/释放、解码格式、欠载、写入出错都记进诊断日志。
 */
@OptIn(UnstableApi::class)
object AudioDiag {
    /** 最近一次 AudioTrack 配置，快照里要用。 */
    @Volatile private var lastTrackConfig: String = "还没建过"
    @Volatile private var lastInputFormat: String = "还没有"
    @Volatile private var underruns = 0
    @Volatile private var lastUnderrunLogAt = 0L

    fun report(context: Context, player: ExoPlayer?, dsp: AudioDspController): String = buildString {
        append("===== 音频快照 ").append(java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())).append(" =====\n")
        val am = context.getSystemService(AudioManager::class.java)
        if (am != null) {
            section("系统混音") {
                line("输出采样率", am.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE))
                line("每缓冲帧数", am.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER))
                line("音频模式", am.mode)
                line("正在放音乐", am.isMusicActive)
                line("媒体音量", "${am.getStreamVolume(AudioManager.STREAM_MUSIC)}/${am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}")
                line("蓝牙 A2DP", runCatching { @Suppress("DEPRECATION") am.isBluetoothA2dpOn }.getOrNull())
                line("扬声器外放", runCatching { @Suppress("DEPRECATION") am.isSpeakerphoneOn }.getOrNull())
                if (Build.VERSION.SDK_INT >= 32) {
                    val sp = am.spatializer
                    line("空间音频", "支持级别 ${sp.immersiveAudioLevel} · 可用 ${sp.isAvailable} · 开启 ${sp.isEnabled} · 头部追踪 ${runCatching { sp.isHeadTrackerAvailable }.getOrNull()}")
                }
            }
        section("可用设备（不代表当前路由）") {
                am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).forEach { d -> append("  - ").append(describe(d)).append('\n') }
                if (Build.VERSION.SDK_INT >= 31) {
                    runCatching { am.communicationDevice }.getOrNull()?.let { line("通话设备", describe(it)) }
                }
            }
        }
        section("播放器") {
            if (player == null) {
                line("状态", "未创建")
            } else {
                runCatching {
                    line("会话", player.audioSessionId)
                    line("状态", "playbackState=${player.playbackState} 播放中=${player.isPlaying} 音量=${player.volume}")
                    line("解码前格式", player.audioFormat?.let(::describe) ?: "无")
                    line("跳过静音", player.skipSilenceEnabled)
                }.onFailure { line("读取失败", it.message) }
            }
            line("最近输入格式", lastInputFormat)
            line("最近 AudioTrack", lastTrackConfig)
            line("累计欠载", underruns)
        }
        section("均衡器") { append(dsp.debugReport()) }
        section("系统可用音效（不代表已启用）") {
            runCatching { AudioEffect.queryEffects() }.getOrNull().orEmpty().forEach { e ->
                append("  - ").append(e.name).append(" · ").append(e.implementor)
                append(" · ").append(e.connectMode).append(" · 类型 ").append(e.type).append('\n')
            }
        }
    }

    private inline fun StringBuilder.section(title: String, body: StringBuilder.() -> Unit) {
        append("[").append(title).append("]\n")
        runCatching { body() }.onFailure { append("  读取失败：").append(it.message).append('\n') }
    }

    private fun StringBuilder.line(key: String, value: Any?) {
        append("  ").append(key).append("：").append(value ?: "—").append('\n')
    }

    fun describe(d: AudioDeviceInfo): String = buildString {
        append(typeName(d.type))
        d.channelCounts.takeIf { it.isNotEmpty() }?.let { append(" 声道=").append(it.joinToString("/")) }
        d.sampleRates.takeIf { it.isNotEmpty() }?.let { append(" 采样率=").append(it.joinToString("/")) }
        d.encodings.takeIf { it.isNotEmpty() }?.let { append(" 编码=").append(it.joinToString("/") { e -> encodingName(e) }) }
    }

    fun describe(f: Format): String =
        "${f.sampleMimeType} ${f.sampleRate}Hz ${f.channelCount}声道 pcm=${encodingName(f.pcmEncoding)} 码率=${f.bitrate}"

    private fun typeName(t: Int): String = when (t) {
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "外放"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "听筒"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "有线耳麦"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "有线耳机"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "蓝牙A2DP"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "蓝牙SCO"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB设备"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB耳机"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        AudioDeviceInfo.TYPE_TELEPHONY -> "电话"
        26 -> "蓝牙LE耳机"
        27 -> "蓝牙LE音箱"
        30 -> "蓝牙LE广播"
        else -> "类型$t"
    }

    private fun encodingName(e: Int): String = when (e) {
        AudioFormat.ENCODING_PCM_16BIT -> "PCM16"
        AudioFormat.ENCODING_PCM_8BIT -> "PCM8"
        AudioFormat.ENCODING_PCM_FLOAT -> "FLOAT"
        21 -> "PCM24"
        22 -> "PCM32"
        AudioFormat.ENCODING_AC3 -> "AC3"
        AudioFormat.ENCODING_E_AC3 -> "EAC3"
        AudioFormat.ENCODING_MP3 -> "MP3"
        AudioFormat.ENCODING_AAC_LC -> "AAC"
        AudioFormat.ENCODING_INVALID, -1 -> "无"
        else -> "#$e"
    }

    private fun channelMaskName(mask: Int): String = when (mask) {
        AudioFormat.CHANNEL_OUT_MONO -> "单声道"
        AudioFormat.CHANNEL_OUT_STEREO -> "立体声"
        AudioFormat.CHANNEL_OUT_5POINT1 -> "5.1"
        AudioFormat.CHANNEL_OUT_7POINT1_SURROUND -> "7.1"
        else -> "掩码0x" + Integer.toHexString(mask)
    }

    private fun describe(c: AudioSink.AudioTrackConfig): String =
        "${encodingName(c.encoding)} ${c.sampleRate}Hz ${channelMaskName(c.channelConfig)} 缓冲=${c.bufferSize}B offload=${c.offload} tunneling=${c.tunneling}"

    /** 挂到播放器上的监听：音频管线每一步都留痕。 */
    val analytics: AnalyticsListener = object : AnalyticsListener {
        override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
            underruns = 0
            lastUnderrunLogAt = 0L
            lastTrackConfig = describe(audioTrackConfig)
            DiagLog.i("音频", "AudioTrack 建好：$lastTrackConfig")
        }

        override fun onAudioTrackReleased(eventTime: AnalyticsListener.EventTime, audioTrackConfig: AudioSink.AudioTrackConfig) {
            lastTrackConfig = "已释放"
            DiagLog.i("音频", "AudioTrack 释放：${describe(audioTrackConfig)}")
        }

        override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: Format, decoderReuseEvaluation: DecoderReuseEvaluation?) {
            lastInputFormat = describe(format)
            DiagLog.i("音频", "输入格式：$lastInputFormat")
        }

        override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
            DiagLog.i("音频", "解码器：$decoderName（${initializationDurationMs}ms）")
        }

        override fun onAudioSessionIdChanged(eventTime: AnalyticsListener.EventTime, audioSessionId: Int) {
            DiagLog.i("音频", "会话换成 $audioSessionId")
        }

        override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
            underruns++
            val now = SystemClock.elapsedRealtime()
            // 欠载可能一秒好几次，5 秒内只记一条，带上累计次数
            if (now - lastUnderrunLogAt > 5000) {
                lastUnderrunLogAt = now
                DiagLog.w("音频", "欠载（声音断续）：缓冲 ${bufferSizeMs}ms，距上次喂数据 ${elapsedSinceLastFeedMs}ms，累计 $underruns 次")
            }
        }

        override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) {
            DiagLog.e("音频", "输出出错", audioSinkError)
        }

        override fun onAudioCodecError(eventTime: AnalyticsListener.EventTime, audioCodecError: Exception) {
            DiagLog.e("音频", "解码出错", audioCodecError)
        }

        private var lastVolume = -1f

        override fun onVolumeChanged(eventTime: AnalyticsListener.EventTime, volume: Float) {
            // 渐弱时每帧都会改，只记明显的变化
            if (kotlin.math.abs(volume - lastVolume) < 0.1f && volume != 0f && volume != 1f) return
            lastVolume = volume
            DiagLog.i("音频", "播放器音量 ${"%.2f".format(volume)}")
        }
    }
}

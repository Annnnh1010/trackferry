package com.trackferry.nativeapp.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import com.trackferry.nativeapp.core.DiagLog
import com.trackferry.nativeapp.core.EqPresets
import com.trackferry.nativeapp.core.TfCoreBridge
import com.trackferry.nativeapp.model.EqBand
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt

data class EqState(
    val enabled: Boolean = true,
    val bypassed: Boolean = false,
    val presetId: String = "flat",
    val bands: List<EqBand> = EqPresets.toBands(EqPresets.presets.first().gainsDb),
    val preampDb: Float = 0f,
    val autoPreamp: Boolean = true,
    val bassBoost: Float = 0f,
    val stereoWidth: Float = 0f,
    val balance: Float = 0f,
    val hardwareAttached: Boolean = false,
    val engineLabel: String = "待播放时启用",
) {
    val active: Boolean get() = enabled && !bypassed && (bands.any { abs(it.gainDb) >= 0.01f } ||
        abs(preampDb) >= 0.01f || bassBoost > 0.005f || stereoWidth > 0.005f || abs(balance) > 0.005f)

    val effectivePreampDb: Float get() {
        val auto = if (autoPreamp) EqPresets.autoPreampDb(bands, stereoWidth, bassBoost) else 0f
        return (preampDb + auto).coerceIn(EqPresets.MIN_EFFECTIVE_PREAMP_DB, 6f)
    }

    fun parameters() = floatArrayOf(
        if (active) 1f else 0f, if (autoPreamp) 1f else 0f, preampDb, bassBoost, stereoWidth, balance,
        *FloatArray(bands.size) { bands[it].gainDb },
    )

    fun description() = "$presetId · ${if (active) "调音" else "直通"} · 前级 ${if (active) effectivePreampDb else 0f}dB" +
        " · 自动补偿 $autoPreamp · 低音 $bassBoost · 声场 $stereoWidth · 平衡 $balance · 频段 ${bands.joinToString(" ") { it.gainDb.toString() }}"
}

class AudioDspController {
    private val state = MutableStateFlow(EqState())
    val eqState: StateFlow<EqState> = state.asStateFlow()
    @Volatile private var session = 0
    @Volatile private var applied: EqState? = null
    @Volatile private var streamFormat = "未开始"
    private val peaks = DoubleArray(7)
    private var lastPeakLog = 0L

    fun restoreState(
        enabled: Boolean, presetId: String, bandGains: List<Float>?, preampDb: Float,
        autoPreamp: Boolean, bassBoost: Float, stereoWidth: Float, balance: Float,
    ) {
        val preset = EqPresets.presets.firstOrNull { it.id == presetId } ?: EqPresets.presets.first()
        val gains = bandGains?.takeIf { it.size == EqPresets.frequenciesHz.size } ?: preset.gainsDb
        state.value = EqState(
            enabled = enabled, presetId = presetId,
            bands = EqPresets.toBands(gains.map { if (it.isFinite()) it else 0f }),
            preampDb = preampDb.safe(-12f, 6f), autoPreamp = autoPreamp,
            bassBoost = bassBoost.safe(0f, 1f), stereoWidth = stereoWidth.safe(0f, 1f),
            balance = balance.safe(-1f, 1f),
        )
    }

    private fun Float.safe(min: Float, max: Float) = if (isFinite()) coerceIn(min, max) else 0f
    private fun halfStep(value: Float, max: Float) = (value.safe(-12f, max) * 2f).roundToInt() / 2f
    fun attachToSession(audioSessionId: Int) { session = audioSessionId }
    fun setEnabled(enabled: Boolean) = state.update { it.copy(enabled = enabled, bypassed = false) }
    fun setBypassed(bypassed: Boolean) = state.update { it.copy(bypassed = bypassed) }
    fun toggleBypass() = state.update { it.copy(bypassed = !it.bypassed) }

    fun selectPreset(presetId: String) {
        if (presetId == "flat") return resetFlat()
        val preset = EqPresets.presets.firstOrNull { it.id == presetId } ?: return
        state.update {
            it.copy(
                presetId = preset.id, bypassed = false, bands = EqPresets.toBands(preset.gainsDb),
                stereoWidth = EqPresets.presetStereoWidth(preset.id), bassBoost = EqPresets.presetBassBoost(preset.id),
            )
        }
    }

    fun updateBandGain(bandIndex: Int, gainDb: Float) {
        if (bandIndex !in state.value.bands.indices) return
        state.update { current ->
            current.copy(presetId = "custom", bypassed = false, bands = current.bands.mapIndexed { index, band ->
                if (index == bandIndex) band.copy(gainDb = halfStep(gainDb, 12f)) else band
            })
        }
    }

    fun setPreampDb(db: Float) = state.update { it.copy(preampDb = halfStep(db, 6f), bypassed = false) }
    fun setAutoPreamp(enabled: Boolean) = state.update { it.copy(autoPreamp = enabled, bypassed = false) }
    fun setBassBoost(strength: Float) = state.update { it.copy(bassBoost = strength.safe(0f, 1f), bypassed = false) }
    fun setStereoWidth(width: Float) = state.update { it.copy(stereoWidth = width.safe(0f, 1f), bypassed = false) }
    fun setBalance(balance: Float) = state.update {
        it.copy(balance = if (abs(balance) < 0.04f) 0f else balance.safe(-1f, 1f), bypassed = false)
    }
    fun resetFlat() = state.update {
        EqState(enabled = it.enabled, hardwareAttached = it.hardwareAttached, engineLabel = it.engineLabel)
    }

    internal fun resetStream(label: String = "待播放时启用") {
        applied = null
        streamFormat = label
        synchronized(peaks) { peaks.fill(0.0) }
        lastPeakLog = 0L
        state.update { it.copy(hardwareAttached = false, engineLabel = label) }
    }

    fun release() {
        session = 0
        resetStream()
    }

    internal fun accept(settings: EqState, format: String, stats: FloatArray) {
        if (applied != settings) {
            streamFormat = format
            val label = if (settings.active) "Rust · 32 位浮点 · 10 段" else "原声直通"
            val processed = settings.copy(hardwareAttached = true, engineLabel = label)
            state.compareAndSet(settings, processed)
            applied = processed
            DiagLog.i("音效", "会话 $session · $format · 已接收 ${settings.description()}")
        }
        synchronized(peaks) {
            for (index in stats.indices) {
                peaks[index] = if (index == 0 || index == 2 || index == 4) maxOf(peaks[index], stats[index].toDouble())
                    else peaks[index] + stats[index]
            }
        }
        if (stats[3] > 0f) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (lastPeakLog == 0L || now - lastPeakLog >= 5000) {
                lastPeakLog = now
                DiagLog.w("音效", "会话 $session · 限幅前超过满幅 · ${peakReport()}")
            }
        }
    }

    private fun peakReport(): String = synchronized(peaks) {
        String.format(Locale.US, "本段 %d 个采样 · 输入峰值 %.4f · 输入满幅 %d · 限幅前峰值 %.4f · 超限 %d · 输出峰值 %.4f · 限幅器压低 %d",
            peaks[6].toLong(), peaks[0], peaks[1].toLong(), peaks[2], peaks[3].toLong(), peaks[4], peaks[5].toLong())
    }

    fun debugReport() = "  会话 $session · $streamFormat\n  请求 ${state.value.description()}\n" +
        "  最近处理 ${applied?.description() ?: "无"}\n  ${peakReport()}\n"

    companion object {
        const val SPECTRUM_BANDS = 32

        fun computeLogSpectrumBands(
            fft: ByteArray, previous: FloatArray = FloatArray(SPECTRUM_BANDS) { 0.06f },
            gravityDecay: Float = 0.065f,
        ): FloatArray {
            val count = fft.size / 2
            val maxBin = (count - 1).coerceAtLeast(1).toDouble()
            return FloatArray(SPECTRUM_BANDS) { band ->
                val first = maxBin.pow(band.toDouble() / SPECTRUM_BANDS).toInt()
                val last = maxBin.pow((band + 1.0) / SPECTRUM_BANDS).toInt().coerceAtMost(count - 1)
                var peak = 0.0
                for (index in first..last) {
                    peak = maxOf(peak, hypot(fft[2 * index].toDouble(), fft[2 * index + 1].toDouble()))
                }
                val level = (ln(1.0 + peak) / ln(129.0)).toFloat() * (0.85f + 0.30f * band / (SPECTRUM_BANDS - 1))
                val raw = level.coerceIn(0.05f, 1f)
                val prev = previous.getOrElse(band) { 0.06f }
                if (raw >= prev) prev * 0.25f + raw * 0.75f else maxOf(raw, prev - gravityDecay)
            }
        }
    }
}

@OptIn(UnstableApi::class)
internal class TrackFerryPcmProcessor(private val dsp: AudioDspController) : BaseAudioProcessor() {
    private var handle = 0L
    private var failed = false
    private var previous: EqState? = null
    private val stats = FloatArray(7)
    private var format = ""

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT && inputAudioFormat.channelCount in 1..32)
            inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun onFlush() {
        if (handle != 0L) TfCoreBridge.closeDsp(handle)
        handle = 0L
        failed = false
        previous = null
        dsp.resetStream()
    }

    override fun onReset() = onFlush()

    override fun queueInput(inputBuffer: ByteBuffer) {
        val length = inputBuffer.remaining()
        if (length == 0) return
        val output = replaceOutputBuffer(length)
        output.put(inputBuffer).flip()
        if (failed) return
        if (handle == 0L) {
            format = "PCM16 · ${inputAudioFormat.sampleRate} Hz · ${inputAudioFormat.channelCount} 声道"
            handle = TfCoreBridge.openDsp(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        }
        val requested = dsp.eqState.value
        val parameters = if (previous === requested) null else requested.parameters()
        if (handle == 0L || !TfCoreBridge.processDsp(handle, output, length, parameters, stats)) {
            failed = true
            dsp.resetStream("调音失败，已切回原声")
            DiagLog.e("音效", "Rust 处理失败 · $format · $length 字节 · 已切回原声")
            return
        }
        previous = requested
        dsp.accept(requested, format, stats)
    }
}

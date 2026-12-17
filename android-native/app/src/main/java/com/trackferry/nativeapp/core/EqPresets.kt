package com.trackferry.nativeapp.core

import com.trackferry.nativeapp.model.EqBand
import com.trackferry.nativeapp.model.EqPreset
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object EqPresets {
    val frequenciesHz = listOf(31, 62, 125, 250, 500, 1000, 2000, 4000, 8000, 16000)
    val frequencyLabels = listOf("31", "62", "125", "250", "500", "1k", "2k", "4k", "8k", "16k")

    val presets: List<EqPreset> = listOf(
        EqPreset("flat", "原声", listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
        EqPreset("pop", "流行", listOf(-1f, 0f, 1.5f, 2.5f, 3.0f, 3.5f, 2.5f, 1.5f, 0.5f, -0.5f)),
        EqPreset("rock", "摇滚", listOf(4.5f, 4.0f, 2.5f, 1.5f, -1.5f, -2.0f, 1.0f, 2.5f, 3.5f, 4.0f)),
        EqPreset("vocal", "人声", listOf(-2.5f, -2.0f, -1.0f, 0.5f, 2.5f, 3.5f, 3.5f, 2.5f, 1.0f, 0.5f)),
        EqPreset("classical", "古典", listOf(3.0f, 2.5f, 1.5f, 0.5f, 0f, 0f, 0.5f, 1.5f, 2.5f, 3.5f)),
        EqPreset("electronic", "电子", listOf(5.0f, 4.5f, 2.5f, 1.0f, 0f, 0.5f, 1.5f, 2.5f, 3.5f, 4.5f)),
        EqPreset("bass", "低音", listOf(6.5f, 6.0f, 4.5f, 2.5f, 0.5f, 0f, 0f, 0f, 0.5f, 0.5f)),
        EqPreset("stereo", "立体声", listOf(1.0f, 0.8f, 0.3f, 0f, 0f, 0f, 0.4f, 0.8f, 1.2f, 1.6f)),
        EqPreset("jazz", "爵士", listOf(2.0f, 1.5f, 1.0f, 2.0f, -1.0f, -1.0f, 0.5f, 1.5f, 2.5f, 2.0f)),
        EqPreset("live", "现场", listOf(-1.5f, 0f, 1.5f, 2.5f, 3.0f, 2.5f, 2.0f, 1.5f, 1.0f, 0.5f)),
        EqPreset("late_night", "深夜", listOf(-3.0f, -2.0f, 0f, 1.5f, 2.0f, 1.5f, 0.5f, -1.0f, -2.5f, -3.5f)),
        EqPreset("hires", "高解析", listOf(1.5f, 1.0f, 0f, -0.5f, 0f, 0.5f, 1.5f, 2.5f, 3.5f, 4.5f)),
    )

    fun presetStereoWidth(presetId: String): Float = when (presetId) {
        "stereo" -> 0.72f
        "live" -> 0.42f
        "classical" -> 0.25f
        else -> 0f
    }

    fun presetBassBoost(presetId: String): Float = when (presetId) {
        "bass" -> 0.55f
        "electronic" -> 0.30f
        else -> 0f
    }

    /**
     * 自动防削波的前级衰减（dB，<= 0），和原生引擎 `tf_dsp::auto_preamp_db` 同一算法：
     * 相邻频段、两端架式滤波器和低音增强会叠加，所以按整条滤波器链在 20 Hz–20 kHz 的合成响应取最高点，
     * 再加声场展宽的侧声道提升。界面上显示的「实际前级」就靠它，和真正处理时一致。
     */
    fun autoPreampDb(bands: List<EqBand>, stereoWidth: Float = 0f, bassBoost: Float = 0f): Float {
        val extraStereo = 20.0 * log10(1.0 + stereoWidth.coerceIn(0f, 1f))
        return -(responsePeakDb(bands.map { it.gainDb }, bassBoost) + extraStereo).coerceIn(0.0, AUTO_PREAMP_MAX_DB).toFloat()
    }

    const val AUTO_PREAMP_MAX_DB = 24.0
    /** 手动 -12 加自动最多 -24。 */
    const val MIN_EFFECTIVE_PREAMP_DB = -36f

    /** 10 段加低音增强在 20 Hz–20 kHz 内合成响应的最高点（dB，>= 0）。 */
    fun responsePeakDb(gainsDb: List<Float>, bassBoost: Float): Double {
        val chain = frequenciesHz.indices.map { i ->
            val gain = gainsDb.getOrElse(i) { 0f }.coerceIn(-12f, 12f).toDouble()
            val freq = frequenciesHz[i].toDouble()
            when (i) {
                0 -> Biquad.shelf(freq, gain, low = true)
                frequenciesHz.lastIndex -> Biquad.shelf(freq, gain, low = false)
                else -> Biquad.peaking(freq, gain)
            }
        } + Biquad.shelf(100.0, 9.0 * bassBoost.coerceIn(0f, 1f), low = true)
        var peak = 0.0
        for (k in 0 until 240) {
            val w = 2 * PI * 20.0 * 1000.0.pow(k / 239.0) / Biquad.RATE
            peak = max(peak, chain.sumOf { it?.magnitudeDb(w) ?: 0.0 })
        }
        return peak
    }

    /** RBJ 系数（已除 a0），只用来算频响。增益接近 0 时为 null（直通）。 */
    private class Biquad(val b0: Double, val b1: Double, val b2: Double, val a1: Double, val a2: Double) {
        fun magnitudeDb(w: Double): Double {
            val (c1, s1, c2, s2) = listOf(cos(w), sin(w), cos(2 * w), sin(2 * w))
            val num = hypot(b0 + b1 * c1 + b2 * c2, b1 * s1 + b2 * s2)
            val den = hypot(1 + a1 * c1 + a2 * c2, a1 * s1 + a2 * s2)
            return 20 * log10(max(num / max(den, 1e-12), 1e-12))
        }

        companion object {
            const val RATE = 48_000.0

            fun peaking(freq: Double, gainDb: Double, q: Double = 1.41): Biquad? {
                if (abs(gainDb) < 0.01 || freq >= RATE * 0.49) return null
                val a = 10.0.pow(gainDb / 40)
                val w0 = 2 * PI * freq / RATE
                val alpha = sin(w0) / (2 * q)
                val a0 = 1 + alpha / a
                return Biquad((1 + alpha * a) / a0, -2 * cos(w0) / a0, (1 - alpha * a) / a0, -2 * cos(w0) / a0, (1 - alpha / a) / a0)
            }

            fun shelf(freq: Double, gainDb: Double, low: Boolean): Biquad? {
                if (abs(gainDb) < 0.01 || freq >= RATE * 0.49) return null
                val a = 10.0.pow(gainDb / 40)
                val w0 = 2 * PI * freq / RATE
                val c = cos(w0)
                val alpha = sin(w0) / 2 * sqrt(max((a + 1 / a) * (1 / 0.9 - 1) + 2, 0.01))
                val k = 2 * sqrt(a) * alpha
                return if (low) {
                    val a0 = (a + 1) + (a - 1) * c + k
                    Biquad(
                        a * ((a + 1) - (a - 1) * c + k) / a0, 2 * a * ((a - 1) - (a + 1) * c) / a0,
                        a * ((a + 1) - (a - 1) * c - k) / a0, -2 * ((a - 1) + (a + 1) * c) / a0,
                        ((a + 1) + (a - 1) * c - k) / a0,
                    )
                } else {
                    val a0 = (a + 1) - (a - 1) * c + k
                    Biquad(
                        a * ((a + 1) + (a - 1) * c + k) / a0, -2 * a * ((a - 1) + (a + 1) * c) / a0,
                        a * ((a + 1) + (a - 1) * c - k) / a0, 2 * ((a - 1) - (a + 1) * c) / a0,
                        ((a + 1) - (a - 1) * c - k) / a0,
                    )
                }
            }
        }
    }

    fun toBands(gainsDb: List<Float>): List<EqBand> {
        return frequenciesHz.indices.map { i ->
            EqBand(
                frequencyHz = frequenciesHz[i],
                label = frequencyLabels[i],
                gainDb = gainsDb.getOrElse(i) { 0f }.coerceIn(-12f, 12f),
            )
        }
    }
}

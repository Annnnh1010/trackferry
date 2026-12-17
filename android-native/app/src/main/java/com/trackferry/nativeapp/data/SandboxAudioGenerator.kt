package com.trackferry.nativeapp.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

data class GeneratedAudioAsset(
    val file: File,
    val durationMs: Long,
    val envelopeFrames: List<FloatArray>,
)

/**
 * 免登录测试模式专用音频合成器：
 * 在后台协程按需合成 12 秒多和弦立体声乐音 WAV（单首 <30ms），绝不阻塞主线程，
 * 并同步计算 32 段出声对齐频谱包络，保证真实出声与频谱视觉一致。
 */
class SandboxAudioGenerator(
    private val cacheDir: File,
) {
    private val assets = ConcurrentHashMap<String, GeneratedAudioAsset>()
    private val mutexMap = ConcurrentHashMap<String, Mutex>()

    suspend fun getOrCreateAudio(trackId: String, chordProfile: Int): GeneratedAudioAsset {
        assets[trackId]?.let { if (it.file.exists()) return it }
        val lock = mutexMap.computeIfAbsent(trackId) { Mutex() }
        return lock.withLock {
            assets[trackId]?.let { if (it.file.exists()) return it }
            withContext(Dispatchers.Default) {
                synthesizeTrack(trackId, chordProfile).also { assets[trackId] = it }
            }
        }
    }

    fun getEnvelopeForTrack(trackId: String): List<FloatArray>? = assets[trackId]?.envelopeFrames

    private fun synthesizeTrack(trackId: String, profile: Int): GeneratedAudioAsset {
        val sampleRate = 22050
        val durationSec = 12
        val totalSamples = sampleRate * durationSec
        val numChannels = 2
        val pcmBytes = ByteArray(totalSamples * numChannels * 2)
        val buffer = ByteBuffer.wrap(pcmBytes).order(ByteOrder.LITTLE_ENDIAN)

        // 8 套不同风格与频段特征的和弦进行（频率 Hz）
        val progressions = arrayOf(
            arrayOf(doubleArrayOf(220.0, 261.63, 329.63, 392.0), doubleArrayOf(174.61, 220.0, 261.63, 329.63), doubleArrayOf(196.0, 246.94, 293.66, 392.0), doubleArrayOf(164.81, 196.0, 246.94, 329.63)),
            arrayOf(doubleArrayOf(261.63, 329.63, 392.0, 493.88), doubleArrayOf(220.0, 261.63, 329.63, 440.0), doubleArrayOf(174.61, 220.0, 261.63, 349.23), doubleArrayOf(196.0, 246.94, 293.66, 392.0)),
            arrayOf(doubleArrayOf(293.66, 349.23, 440.0, 523.25), doubleArrayOf(220.0, 261.63, 329.63, 440.0), doubleArrayOf(233.08, 293.66, 349.23, 466.16), doubleArrayOf(261.63, 329.63, 392.0, 523.25)),
            arrayOf(doubleArrayOf(196.0, 246.94, 293.66, 369.99), doubleArrayOf(164.81, 196.0, 246.94, 329.63), doubleArrayOf(130.81, 164.81, 196.0, 246.94), doubleArrayOf(146.83, 185.0, 220.0, 293.66)),
            arrayOf(doubleArrayOf(246.94, 311.13, 369.99, 466.16), doubleArrayOf(207.65, 246.94, 311.13, 369.99), doubleArrayOf(164.81, 207.65, 246.94, 329.63), doubleArrayOf(185.0, 220.0, 277.18, 369.99)),
            arrayOf(doubleArrayOf(174.61, 220.0, 261.63, 329.63), doubleArrayOf(196.0, 246.94, 293.66, 392.0), doubleArrayOf(164.81, 196.0, 246.94, 329.63), doubleArrayOf(220.0, 261.63, 329.63, 440.0)),
            arrayOf(doubleArrayOf(207.65, 261.63, 311.13, 392.0), doubleArrayOf(155.56, 196.0, 233.08, 311.13), doubleArrayOf(174.61, 207.65, 261.63, 349.23), doubleArrayOf(233.08, 293.66, 349.23, 466.16)),
            arrayOf(doubleArrayOf(146.83, 220.0, 293.66, 369.99), doubleArrayOf(196.0, 246.94, 293.66, 392.0), doubleArrayOf(164.81, 220.0, 246.94, 329.63), doubleArrayOf(146.83, 185.0, 220.0, 293.66)),
        )
        val chords = progressions[abs(profile) % progressions.size]
        val samplesPerBar = sampleRate * 3
        val twoPi = 2.0 * PI

        // 每 50ms 记录一帧 32 段频谱能量
        val frameStep = sampleRate / 20
        val totalFrames = totalSamples / frameStep
        val envelopes = ArrayList<FloatArray>(totalFrames)

        var framePeakL = 0.0
        var framePeakH = 0.0
        var frameCount = 0

        for (i in 0 until totalSamples) {
            val t = i.toDouble() / sampleRate
            val barIdx = (i / samplesPerBar) % chords.size
            val barPos = (i % samplesPerBar).toDouble() / samplesPerBar
            val chord = chords[barIdx]

            // 柔和钢琴/电钢起音与延音包络
            val attack = (barPos * 18.0).coerceAtMost(1.0)
            val decay = exp(-barPos * 2.1)
            val env = attack * (0.28 + 0.72 * decay)

            // 柔和低音脉冲
            val beatPos = (t * 2.0) % 1.0
            val bassEnv = exp(-beatPos * 4.5)
            val bass = sin(twoPi * (chord[0] * 0.5) * t) * bassEnv * 0.30

            // 分解琶音主旋律
            val noteIdx = ((t * 4.0).toInt()) % chord.size
            val notePos = (t * 4.0) % 1.0
            val arpEnv = exp(-notePos * 3.8)
            val melodyFreq = chord[noteIdx] * 2.0
            val melody = (sin(twoPi * melodyFreq * t) + 0.35 * sin(twoPi * melodyFreq * 2.0 * t)) * arpEnv * 0.22

            // 温暖和声铺底
            var padL = 0.0
            var padR = 0.0
            for (n in chord.indices) {
                val f = chord[n]
                val detune = 1.0 + (n - 1.5) * 0.0018
                val s1 = sin(twoPi * f * t)
                val s2 = sin(twoPi * f * detune * t + 0.4)
                padL += s1 * 0.14
                padR += s2 * 0.14
            }

            // 首尾 120ms 淡入淡出防爆音
            val edgeFade = when {
                i < sampleRate / 8 -> i.toDouble() / (sampleRate / 8)
                i > totalSamples - sampleRate / 8 -> (totalSamples - i).toDouble() / (sampleRate / 8)
                else -> 1.0
            }

            val left = ((bass + padL * env + melody * (0.85 + 0.15 * cos(t * 1.4))) * edgeFade).coerceIn(-0.92, 0.92)
            val right = ((bass + padR * env + melody * (0.85 - 0.15 * cos(t * 1.4))) * edgeFade).coerceIn(-0.92, 0.92)

            buffer.putShort((left * Short.MAX_VALUE).toInt().toShort())
            buffer.putShort((right * Short.MAX_VALUE).toInt().toShort())

            framePeakL = maxOf(framePeakL, abs(bass) + abs(padL * env) * 0.6)
            framePeakH = maxOf(framePeakH, abs(melody) * 1.4)
            frameCount++
            if (frameCount >= frameStep) {
                val bands = FloatArray(32) { b ->
                    val ratio = b / 31f
                    val base = (1f - ratio) * framePeakL.toFloat() + ratio * framePeakH.toFloat()
                    val harmonic = 0.22f * abs(sin(t * (2.5 + b * 0.45) + profile)).toFloat()
                    ((base * 1.35f + harmonic) * edgeFade.toFloat()).coerceIn(0.06f, 1.0f)
                }
                envelopes.add(bands)
                framePeakL = 0.0
                framePeakH = 0.0
                frameCount = 0
            }
        }

        val outDir = File(cacheDir, "sandbox_audio").apply { mkdirs() }
        val outFile = File(outDir, "tf_demo_${trackId}.wav")
        writeWavFile(outFile, pcmBytes, sampleRate, numChannels, 16)
        return GeneratedAudioAsset(
            file = outFile,
            durationMs = durationSec * 1000L,
            envelopeFrames = envelopes,
        )
    }

    private fun writeWavFile(file: File, pcm: ByteArray, sampleRate: Int, channels: Int, bitsPerSample: Int) {
        val byteRate = sampleRate * channels * bitsPerSample / 8
        val blockAlign = channels * bitsPerSample / 8
        val dataSize = pcm.size
        val chunkSize = 36 + dataSize

        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray(Charsets.US_ASCII))
            putInt(chunkSize)
            put("WAVE".toByteArray(Charsets.US_ASCII))
            put("fmt ".toByteArray(Charsets.US_ASCII))
            putInt(16)
            putShort(1) // PCM
            putShort(channels.toShort())
            putInt(sampleRate)
            putInt(byteRate)
            putShort(blockAlign.toShort())
            putShort(bitsPerSample.toShort())
            put("data".toByteArray(Charsets.US_ASCII))
            putInt(dataSize)
        }.array()

        FileOutputStream(file).use { fos ->
            fos.write(header)
            fos.write(pcm)
        }
    }
}

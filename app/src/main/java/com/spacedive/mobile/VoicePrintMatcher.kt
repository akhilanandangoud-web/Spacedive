package com.spacedive.mobile

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import kotlin.math.*

object VoicePrintMatcher {
    private const val SAMPLE_RATE = 16000
    private val BAND_FREQS = doubleArrayOf(
        130.0, 200.0, 300.0, 440.0, 630.0, 880.0,
        1200.0, 1600.0, 2100.0, 2700.0, 3300.0, 3900.0
    )

    @SuppressLint("MissingPermission")
    fun recordSample(durationMs: Int = 2500): ShortArray? {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val buf = ShortArray(totalSamples)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf * 2, 8192)
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            return null
        }
        val aec = if (AcousticEchoCanceler.isAvailable()) runCatching { AcousticEchoCanceler.create(recorder.audioSessionId) }.getOrNull() else null
        val ns = if (NoiseSuppressor.isAvailable()) runCatching { NoiseSuppressor.create(recorder.audioSessionId) }.getOrNull() else null
        return try {
            recorder.startRecording()
            var offset = 0
            while (offset < totalSamples) {
                val read = recorder.read(buf, offset, minOf(1024, totalSamples - offset))
                if (read <= 0) break
                offset += read
            }
            if (offset < SAMPLE_RATE / 4) null else buf.copyOf(offset)
        } catch (_: Exception) {
            null
        } finally {
            runCatching { recorder.stop() }
            runCatching { aec?.release() }
            runCatching { ns?.release() }
            runCatching { recorder.release() }
        }
    }

    fun extractFingerprint(samples: ShortArray): FloatArray? {
        val frameSize = 400
        val hop = 200
        if (samples.size < frameSize * 4) return null

        val bandSum = DoubleArray(BAND_FREQS.size)
        var f0Sum = 0.0
        var zcrSum = 0.0
        var voicedCount = 0

        var start = 0
        while (start + frameSize <= samples.size) {
            var energy = 0.0
            var zc = 0
            for (i in 0 until frameSize) {
                val s = samples[start + i].toDouble()
                energy += s * s
                if (i > 0 && ((samples[start + i] >= 0) != (samples[start + i - 1] >= 0))) zc++
            }
            val rms = sqrt(energy / frameSize)
            val zcr = zc.toDouble() / frameSize

            if (rms > 220.0 && zcr < 0.38) {
                for (b in BAND_FREQS.indices) {
                    val power = goertzelPower(samples, start, frameSize, BAND_FREQS[b])
                    bandSum[b] += ln(1.0 + power)
                }
                val f0 = estimatePitchHz(samples, start, frameSize)
                if (f0 > 0.0) {
                    f0Sum += f0
                    zcrSum += zcr
                    voicedCount++
                }
            }
            start += hop
        }

        if (voicedCount < 4) return null

        val out = FloatArray(14)
        var norm = 0.0
        for (b in 0 until 12) {
            val v = bandSum[b] / voicedCount
            out[b] = v.toFloat()
            norm += v * v
        }
        val denom = sqrt(norm).coerceAtLeast(1e-6)
        for (b in 0 until 12) out[b] = (out[b] / denom).toFloat()
        out[12] = (f0Sum / voicedCount).toFloat()
        out[13] = (zcrSum / voicedCount).toFloat()
        return out
    }

    fun similarity(enrolled: FloatArray, candidate: FloatArray): Float {
        if (enrolled.size != 14 || candidate.size != 14) return 0f
        var dot = 0f
        for (i in 0 until 12) dot += enrolled[i] * candidate[i]
        val specSim = dot.coerceIn(0f, 1f)
        val pitchSim = 1f - (abs(enrolled[12] - candidate[12]) / 130f).coerceIn(0f, 1f)
        val zcrSim = 1f - (abs(enrolled[13] - candidate[13]) / 0.25f).coerceIn(0f, 1f)
        return (specSim * 0.65f) + (pitchSim * 0.25f) + (zcrSim * 0.10f)
    }

    private fun goertzelPower(samples: ShortArray, offset: Int, len: Int, freq: Double): Double {
        val omega = 2.0 * PI * freq / SAMPLE_RATE
        val coeff = 2.0 * cos(omega)
        var q0: Double
        var q1 = 0.0
        var q2 = 0.0
        for (i in 0 until len) {
            val x = samples[offset + i].toDouble() / 32768.0
            q0 = coeff * q1 - q2 + x
            q2 = q1
            q1 = q0
        }
        return (q1 * q1 + q2 * q2 - q1 * q2 * coeff).coerceAtLeast(0.0)
    }

    private fun estimatePitchHz(samples: ShortArray, offset: Int, len: Int): Double {
        var bestLag = -1
        var bestCorr = 0.0
        for (lag in 50..200) {
            var sum = 0.0
            val limit = len - lag
            var i = 0
            while (i < limit) {
                sum += samples[offset + i].toDouble() * samples[offset + i + lag].toDouble()
                i += 2
            }
            if (sum > bestCorr) {
                bestCorr = sum
                bestLag = lag
            }
        }
        return if (bestLag > 0) SAMPLE_RATE.toDouble() / bestLag else 0.0
    }
}

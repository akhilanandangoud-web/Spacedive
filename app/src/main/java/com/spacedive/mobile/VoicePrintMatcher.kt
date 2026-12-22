package com.spacedive.mobile

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.sqrt

object VoicePrintMatcher {
    private const val SAMPLE_RATE = 16000
    private val BANDS = floatArrayOf(
        180f, 300f, 450f, 650f, 900f, 1200f, 1600f, 2100f, 2700f, 3400f, 4200f, 5200f
    )

    @SuppressLint("MissingPermission")
    fun captureVector(durationMs: Int): Pair<FloatArray, Double>? {
        val totalSamples = (SAMPLE_RATE * durationMs) / 1000
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) return null
        val bufSize = max(minBuf * 2, totalSamples * 2)
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufSize
            )
        } catch (_: Throwable) {
            return null
        }
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            try { recorder.release() } catch (_: Throwable) {}
            return null
        }
        val pcm = ShortArray(totalSamples)
        var read = 0
        try {
            recorder.startRecording()
            while (read < totalSamples) {
                val n = recorder.read(pcm, read, totalSamples - read)
                if (n <= 0) break
                read += n
            }
        } catch (_: Throwable) {
            return null
        } finally {
            try { recorder.stop() } catch (_: Throwable) {}
            try { recorder.release() } catch (_: Throwable) {}
        }
        if (read < SAMPLE_RATE / 5) return null
        return extractFeatures(pcm, read) to computeRms(pcm, read)
    }

    fun enrollFromMic(ctx: Context, durationMs: Int = 3000): Pair<Boolean, String> {
        val res = captureVector(durationMs) ?: return false to "Mic unavailable"
        val (vec, rms) = res
        if (rms < 220.0) return false to "Too quiet — speak clearly for 3 seconds"
        Prefs.setVoicePrint(ctx, vec.joinToString(",") { "%.5f".format(it) })
        Prefs.setVoiceMatchEnabled(ctx, true)
        return true to "Voice enrolled!"
    }

    fun hasEnrollment(ctx: Context): Boolean = Prefs.getVoicePrint(ctx).isNotBlank()

    fun similarityWithEnrolled(ctx: Context, candidate: FloatArray): Float {
        val raw = Prefs.getVoicePrint(ctx)
        if (raw.isBlank()) return 1f
        val parts = raw.split(",").mapNotNull { it.toFloatOrNull() }
        if (parts.size != candidate.size) return 1f
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in candidate.indices) {
            dot += parts[i] * candidate[i]
            na += parts[i] * parts[i]
            nb += candidate[i] * candidate[i]
        }
        val denom = sqrt(na) * sqrt(nb)
        return if (denom > 1e-6f) (dot / denom).coerceIn(0f, 1f) else 0f
    }

    private fun computeRms(pcm: ShortArray, len: Int): Double {
        var sum = 0.0
        for (i in 0 until len) {
            val v = pcm[i].toDouble()
            sum += v * v
        }
        return sqrt(sum / max(1, len))
    }

    private fun extractFeatures(pcm: ShortArray, len: Int): FloatArray {
        val frameSize = 512
        val hop = 256
        val acc = FloatArray(BANDS.size + 1)
        var frames = 0
        var idx = 0
        while (idx + frameSize <= len) {
            var frameEnergy = 0.0
            var zcr = 0
            for (i in 0 until frameSize) {
                val s = pcm[idx + i].toDouble()
                frameEnergy += s * s
                if (i > 0 && ((pcm[idx + i] >= 0 && pcm[idx + i - 1] < 0) || (pcm[idx + i] < 0 && pcm[idx + i - 1] >= 0))) {
                    zcr++
                }
            }
            if (sqrt(frameEnergy / frameSize) > 160.0) {
                for (b in BANDS.indices) {
                    acc[b] += ln(1.0 + goertzel(pcm, idx, frameSize, BANDS[b])).toFloat()
                }
                acc[BANDS.size] += (zcr.toFloat() / frameSize) * 10f
                frames++
            }
            idx += hop
        }
        if (frames == 0) return FloatArray(BANDS.size + 1)
        for (i in acc.indices) acc[i] /= frames
        val mean = acc.average().toFloat()
        for (i in acc.indices) acc[i] -= mean
        var norm = 0f
        for (v in acc) norm += v * v
        norm = sqrt(norm)
        if (norm > 1e-6f) {
            for (i in acc.indices) acc[i] /= norm
        }
        return acc
    }

    private fun goertzel(pcm: ShortArray, offset: Int, n: Int, freq: Float): Double {
        val k = (0.5 + (n * freq) / SAMPLE_RATE).toInt()
        val omega = (2.0 * PI * k) / n
        val coeff = 2.0 * cos(omega)
        var q0 = 0.0
        var q1 = 0.0
        var q2 = 0.0
        for (i in 0 until n) {
            val w = 0.54 - 0.46 * cos((2.0 * PI * i) / (n - 1))
            q0 = coeff * q1 - q2 + pcm[offset + i] * w
            q2 = q1
            q1 = q0
        }
        return abs(q1 * q1 + q2 * q2 - q1 * q2 * coeff)
    }
}

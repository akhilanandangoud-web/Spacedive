package com.spacedive.mobile

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlin.math.abs
import kotlin.math.sqrt

object VoicePrintMatcher {
    private const val SAMPLE_RATE = 16000

    fun extractFeatures(pcm: ByteArray): FloatArray {
        val count = pcm.size / 2
        if (count < 400) return floatArrayOf(0f, 0f, 0f)
        var energySum = 0.0; var zcr = 0; var prev = 0; var lowSum = 0.0; var highSum = 0.0
        for (i in 0 until count) {
            val lo = pcm[i * 2].toInt() and 0xFF
            val hi = pcm[i * 2 + 1].toInt()
            val s = (hi shl 8) or lo
            val norm = s / 32768.0
            energySum += norm * norm
            if ((s >= 0 && prev < 0) || (s < 0 && prev >= 0)) zcr++
            highSum += abs(s - prev) / 32768.0
            lowSum += abs(norm)
            prev = s
        }
        return floatArrayOf(
            sqrt(energySum / count).toFloat(),
            zcr.toFloat() / count.toFloat(),
            if (lowSum > 0.001) (highSum / lowSum).toFloat() else 0f
        )
    }

    fun enrollThreeSeconds(ctx: Context): Boolean {
        return try {
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuf <= 0) return false
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 2
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) { recorder.release(); return false }
            val totalBytes = SAMPLE_RATE * 2 * 3
            val out = ByteArray(totalBytes)
            var offset = 0
            recorder.startRecording()
            try {
                while (offset < totalBytes) {
                    val read = recorder.read(out, offset, minOf(minBuf, totalBytes - offset))
                    if (read <= 0) break
                    offset += read
                }
            } finally {
                try { recorder.stop() } catch (_: Throwable) {}
                recorder.release()
            }
            if (offset < 8000) return false
            val feat = extractFeatures(out.copyOf(offset))
            if (feat[0] < 0.005f) return false
            Prefs.setVoicePrint(ctx, "${feat[0]},${feat[1]},${feat[2]}")
            Prefs.setVoiceMatch(ctx, true)
            true
        } catch (_: Throwable) { false }
    }

    fun matches(ctx: Context, pcm: ByteArray): Boolean {
        if (!Prefs.isVoiceMatch(ctx)) return true
        val saved = Prefs.getVoicePrint(ctx)
        if (saved.isBlank()) return true
        val parts = saved.split(",").mapNotNull { it.toFloatOrNull() }
        if (parts.size < 3) return true
        val cur = extractFeatures(pcm)
        return abs(cur[1] - parts[1]) < 0.14f && abs(cur[2] - parts[2]) < 0.45f
    }
}

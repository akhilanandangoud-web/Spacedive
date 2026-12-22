package com.spacedive.mobile

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.sqrt

object GroqVoiceEngine {
    private const val SAMPLE_RATE = 16000

    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    @SuppressLint("MissingPermission")
    fun recordUtterance(
        shouldStop: () -> Boolean,
        isBlocked: () -> Boolean,
        maxWaitForSpeechMs: Long = 10000L,
        maxUtteranceMs: Long = 5500L,
        onHearingSpeech: () -> Unit = {},
        onMicMuted: () -> Unit = {}
    ): ShortArray? {
        val chunkSamples = SAMPLE_RATE / 10
        val minBuf = try {
            AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        } catch (_: Throwable) { -1 }
        if (minBuf <= 0) return null

        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
                max(minBuf * 2, chunkSamples * 4)
            )
        } catch (_: Throwable) { return null }

        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            try { recorder.release() } catch (_: Throwable) {}
            return null
        }

        val chunk = ShortArray(chunkSamples)
        val rawPcm = ByteArrayOutputStream(SAMPLE_RATE * 4)
        val preRoll = ArrayList<ShortArray>(4)
        var speaking = false
        var silenceChunks = 0
        var zeroChunks = 0
        var waitedMs = 0L
        var speechMs = 0L
        var noiseFloor = 40.0
        var calibrated = false

        fun appendSamples(buf: ShortArray, count: Int) {
            for (i in 0 until count) {
                val s = buf[i].toInt()
                rawPcm.write(s and 0xFF)
                rawPcm.write((s shr 8) and 0xFF)
            }
        }

        try {
            recorder.startRecording()
            while (!shouldStop()) {
                if (isBlocked()) return null
                val n = recorder.read(chunk, 0, chunkSamples)
                if (n <= 0) break
                val rms = computeRms(chunk, n)

                if (rms < 0.5) {
                    zeroChunks++
                    if (zeroChunks >= 20 && !speaking) {
                        try { onMicMuted() } catch (_: Throwable) {}
                        return null
                    }
                } else {
                    zeroChunks = 0
                }

                if (!speaking) {
                    if (!calibrated && rms > 1.0) {
                        noiseFloor = (noiseFloor * 0.7) + (rms * 0.3)
                        if (waitedMs >= 300L) calibrated = true
                    }
                    val startThresh = max(90.0, noiseFloor * 2.1)
                    if (preRoll.size >= 4) preRoll.removeAt(0)
                    preRoll.add(chunk.copyOf(n))
                    if (rms > startThresh) {
                        speaking = true
                        silenceChunks = 0
                        try { onHearingSpeech() } catch (_: Throwable) {}
                        for (pr in preRoll) appendSamples(pr, pr.size)
                        preRoll.clear()
                    } else {
                        waitedMs += 100L
                        if (waitedMs >= maxWaitForSpeechMs) return null
                    }
                } else {
                    appendSamples(chunk, n)
                    speechMs += 100L
                    val endThresh = max(65.0, noiseFloor * 1.5)
                    if (rms < endThresh) {
                        silenceChunks++
                        if (silenceChunks >= 8 && speechMs >= 450L) break
                    } else {
                        silenceChunks = 0
                    }
                    if (speechMs >= maxUtteranceMs) break
                }
            }
        } catch (_: Throwable) {
            return null
        } finally {
            try { recorder.stop() } catch (_: Throwable) {}
            try { recorder.release() } catch (_: Throwable) {}
        }

        val bytes = rawPcm.toByteArray()
        val sampleCount = bytes.size / 2
        if (!speaking || sampleCount < SAMPLE_RATE / 4) return null
        return ShortArray(sampleCount) { i ->
            val lo = bytes[i * 2].toInt() and 0xFF
            val hi = bytes[i * 2 + 1].toInt() shl 8
            (hi or lo).toShort()
        }
    }

    fun transcribeWithGroq(ctx: Context, pcm: ShortArray): Pair<String?, String?> {
        val key = Prefs.getGroqApiKey(ctx).ifBlank {
            val fallback = Prefs.getApiKey(ctx)
            if (fallback.startsWith("gsk_")) fallback else ""
        }
        if (key.isBlank()) return null to "Set Groq API key"

        val wavBytes = encodeWav(pcm, SAMPLE_RATE)
        val langCode = Prefs.getVoiceLang(ctx).substringBefore("-").lowercase()

        val bodyBuilder = MultipartBody.Builder()
            .setType(MultipartBody.FORM)
            .addFormDataPart("file", "speech.wav", wavBytes.toRequestBody("audio/wav".toMediaType()))
            .addFormDataPart("model", "whisper-large-v3-turbo")
            .addFormDataPart("response_format", "json")
            .addFormDataPart("temperature", "0")

        if (langCode == "te" || langCode == "hi") {
            bodyBuilder.addFormDataPart("language", langCode)
        }

        val req = Request.Builder()
            .url("https://api.groq.com/openai/v1/audio/transcriptions")
            .addHeader("Authorization", "Bearer $key")
            .post(bodyBuilder.build())
            .build()

        return try {
            http.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) return null to "Groq STT HTTP ${resp.code}"
                JSONObject(raw).optString("text", "").trim() to null
            }
        } catch (t: Throwable) {
            null to (t.message?.take(36) ?: "Groq STT timeout")
        }
    }

    private fun computeRms(pcm: ShortArray, len: Int): Double {
        var sum = 0.0
        for (i in 0 until len) { val v = pcm[i].toDouble(); sum += v * v }
        return sqrt(sum / max(1, len))
    }

    private fun encodeWav(pcm: ShortArray, sampleRate: Int): ByteArray {
        val dataSize = pcm.size * 2
        val out = ByteArrayOutputStream(44 + dataSize)
        fun writeStr(s: String) { out.write(s.toByteArray(Charsets.US_ASCII)) }
        fun writeIntLE(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
        }
        fun writeShortLE(v: Int) { out.write(v and 0xFF); out.write((v shr 8) and 0xFF) }

        writeStr("RIFF"); writeIntLE(36 + dataSize); writeStr("WAVE")
        writeStr("fmt "); writeIntLE(16); writeShortLE(1); writeShortLE(1)
        writeIntLE(sampleRate); writeIntLE(sampleRate * 2); writeShortLE(2); writeShortLE(16)
        writeStr("data"); writeIntLE(dataSize)
        for (s in pcm) {
            out.write(s.toInt() and 0xFF)
            out.write((s.toInt() shr 8) and 0xFF)
        }
        return out.toByteArray()
    }
}

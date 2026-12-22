package com.spacedive.mobile

import android.content.Context
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

class GroqVoiceEngine(
    private val context: Context,
    private val onHearing: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
    private val onTranscript: (String) -> Unit
) {
    companion object { private const val SAMPLE_RATE = 16000 }

    @Volatile private var running = false
    private var workerThread: Thread? = null

    private val client = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .build()

    fun start(isSpeakerActive: () -> Boolean, isBusy: () -> Boolean) {
        if (running) return
        running = true
        workerThread = Thread({ loop(isSpeakerActive, isBusy) }, "SpaceDiveGroqMic").apply {
            isDaemon = true; start()
        }
    }

    fun stop() {
        running = false
        try { workerThread?.interrupt() } catch (_: Throwable) {}
        workerThread = null
    }

    private fun isMediaOrCallPlaying(): Boolean {
        return try {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val inCall = am.mode == AudioManager.MODE_IN_CALL || am.mode == AudioManager.MODE_IN_COMMUNICATION
            inCall || (Prefs.isYoutubeShield(context) && am.isMusicActive)
        } catch (_: Throwable) { false }
    }

    private fun loop(isSpeakerActive: () -> Boolean, isBusy: () -> Boolean) {
        val minBuf = AudioRecord.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBuf <= 0) { onError("Mic init failed"); return }
        val recorder = try {
            AudioRecord(
                MediaRecorder.AudioSource.MIC, SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 3
            )
        } catch (_: Throwable) { null }
        if (recorder == null || recorder.state != AudioRecord.STATE_INITIALIZED) {
            try { recorder?.release() } catch (_: Throwable) {}
            onError("Mic permission needed"); return
        }

        val readBuf = ByteArray(minBuf)
        val speechOut = ByteArrayOutputStream()
        var noiseFloor = 220.0; var speaking = false; var silentMs = 0L; var speechStartMs = 0L

        try {
            recorder.startRecording()
            while (running) {
                if (isSpeakerActive() || isBusy() || isMediaOrCallPlaying()) {
                    if (speaking) { speaking = false; speechOut.reset(); onHearing(false) }
                    Thread.sleep(140); continue
                }
                val n = recorder.read(readBuf, 0, readBuf.size)
                if (n <= 0) { Thread.sleep(25); continue }

                val rms = computeRms(readBuf, n)
                val threshold = (noiseFloor * 2.0).coerceIn(300.0, 1300.0)
                val chunkMs = (n * 1000L) / (SAMPLE_RATE * 2L)

                if (rms > threshold) {
                    if (!speaking) {
                        speaking = true; speechOut.reset()
                        speechStartMs = System.currentTimeMillis(); silentMs = 0L; onHearing(true)
                    }
                    speechOut.write(readBuf, 0, n); silentMs = 0L
                    if (System.currentTimeMillis() - speechStartMs > 7500L) {
                        val pcm = speechOut.toByteArray()
                        speaking = false; speechOut.reset(); onHearing(false)
                        handleUtterance(pcm)
                    }
                } else {
                    if (speaking) {
                        speechOut.write(readBuf, 0, n); silentMs += chunkMs
                        if (silentMs >= 600L) {
                            val pcm = speechOut.toByteArray()
                            speaking = false; speechOut.reset(); onHearing(false)
                            if (pcm.size > SAMPLE_RATE) handleUtterance(pcm)
                        }
                    } else {
                        noiseFloor = noiseFloor * 0.94 + rms * 0.06
                    }
                }
            }
        } catch (_: InterruptedException) {
        } catch (_: Throwable) {
        } finally {
            try { recorder.stop() } catch (_: Throwable) {}
            try { recorder.release() } catch (_: Throwable) {}
        }
    }

    private fun handleUtterance(pcm: ByteArray) {
        if (!VoicePrintMatcher.matches(context, pcm)) return
        val key = Prefs.getGroqKey(context)
        if (key.isBlank()) return
        val text = transcribeWav(pcmToWav(pcm), key)
        if (!text.isNullOrBlank()) onTranscript(text.trim())
    }

    private fun computeRms(buf: ByteArray, len: Int): Double {
        val samples = len / 2
        if (samples <= 0) return 0.0
        var sum = 0.0
        for (i in 0 until samples) {
            val s = (buf[i * 2 + 1].toInt() shl 8) or (buf[i * 2].toInt() and 0xFF)
            sum += s.toDouble() * s.toDouble()
        }
        return sqrt(sum / samples)
    }

    private fun pcmToWav(pcm: ByteArray): ByteArray {
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray()); header.putInt(pcm.size + 36)
        header.put("WAVE".toByteArray()); header.put("fmt ".toByteArray())
        header.putInt(16); header.putShort(1.toShort()); header.putShort(1.toShort())
        header.putInt(SAMPLE_RATE); header.putInt(SAMPLE_RATE * 2)
        header.putShort(2.toShort()); header.putShort(16.toShort())
        header.put("data".toByteArray()); header.putInt(pcm.size)
        val out = ByteArray(44 + pcm.size)
        System.arraycopy(header.array(), 0, out, 0, 44)
        System.arraycopy(pcm, 0, out, 44, pcm.size)
        return out
    }

    private fun transcribeWav(wav: ByteArray, apiKey: String): String? {
        return try {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", "whisper-large-v3-turbo")
                .addFormDataPart("response_format", "json")
                .addFormDataPart("file", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
                .build()
            val req = Request.Builder()
                .url("https://api.groq.com/openai/v1/audio/transcriptions")
                .addHeader("Authorization", "Bearer $apiKey")
                .post(body).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val raw = resp.body?.string() ?: return@use null
                val txt = JSONObject(raw).optString("text", "").trim()
                if (txt.length < 2) null else txt
            }
        } catch (_: Throwable) { null }
    }
}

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
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

class GroqVoiceEngine(
    private val context: Context,
    private val onHearing: (Boolean) -> Unit,
    private val onBubble: (String) -> Unit,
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
        if (minBuf <= 0) { onBubble("Mic init error"); return }

        var recorder = createRecorder(MediaRecorder.AudioSource.VOICE_RECOGNITION, minBuf)
        if (recorder == null) recorder = createRecorder(MediaRecorder.AudioSource.MIC, minBuf)
        if (recorder == null) { onBubble("Mic permission denied"); return }

        val readBuf = ByteArray(minBuf)
        val speechOut = ByteArrayOutputStream()
        val preRoll = ArrayDeque<ByteArray>()
        var preRollBytes = 0
        val maxPreRollBytes = SAMPLE_RATE * 2 / 2

        var noiseFloor = 140.0; var speaking = false; var silentMs = 0L; var speechStartMs = 0L; var zeroChunks = 0

        try {
            recorder.startRecording()
            while (running) {
                if (isSpeakerActive() || isBusy() || isMediaOrCallPlaying()) {
                    if (speaking) { speaking = false; speechOut.reset(); onHearing(false) }
                    preRoll.clear(); preRollBytes = 0
                    Thread.sleep(140); continue
                }
                val n = recorder.read(readBuf, 0, readBuf.size)
                if (n <= 0) { Thread.sleep(25); continue }

                val rms = computeRms(readBuf, n)
                if (rms < 1.0) {
                    zeroChunks++
                    if (zeroChunks == 60) onBubble("Mic muted by HyperOS")
                    continue
                } else zeroChunks = 0

                val threshold = (noiseFloor * 1.85).coerceIn(190.0, 580.0)
                val chunkMs = (n * 1000L) / (SAMPLE_RATE * 2L)

                if (rms > threshold) {
                    if (!speaking) {
                        speaking = true; speechOut.reset()
                        while (preRoll.isNotEmpty()) speechOut.write(preRoll.removeFirst())
                        preRollBytes = 0
                        speechStartMs = System.currentTimeMillis(); silentMs = 0L; onHearing(true)
                    }
                    speechOut.write(readBuf, 0, n); silentMs = 0L
                    if (System.currentTimeMillis() - speechStartMs > 8000L) {
                        val pcm = speechOut.toByteArray()
                        speaking = false; speechOut.reset(); onHearing(false); handleUtterance(pcm)
                    }
                } else {
                    if (speaking) {
                        speechOut.write(readBuf, 0, n); silentMs += chunkMs
                        if (silentMs >= 750L) {
                            val pcm = speechOut.toByteArray()
                            speaking = false; speechOut.reset(); onHearing(false)
                            if (pcm.size > SAMPLE_RATE / 2) handleUtterance(pcm)
                        }
                    } else {
                        preRoll.addLast(readBuf.copyOf(n)); preRollBytes += n
                        while (preRollBytes > maxPreRollBytes && preRoll.isNotEmpty()) {
                            preRollBytes -= preRoll.removeFirst().size
                        }
                        noiseFloor = (noiseFloor * 0.93 + rms * 0.07).coerceAtMost(350.0)
                    }
                }
            }
        } catch (_: InterruptedException) {
        } catch (t: Throwable) {
            onBubble("Mic error: ${t.javaClass.simpleName}")
        } finally {
            try { recorder.stop() } catch (_: Throwable) {}
            try { recorder.release() } catch (_: Throwable) {}
        }
    }

    private fun createRecorder(source: Int, minBuf: Int): AudioRecord? {
        return try {
            val r = AudioRecord(source, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, minBuf * 3)
            if (r.state == AudioRecord.STATE_INITIALIZED) r else { r.release(); null }
        } catch (_: Throwable) { null }
    }

    private fun handleUtterance(pcm: ByteArray) {
        if (!VoicePrintMatcher.matches(context, pcm)) return
        val key = Prefs.getGroqKey(context)
        if (key.isBlank()) { onBubble("Paste Groq key in •••"); return }
        val (text, err) = transcribeWav(pcmToWav(pcm), key)
        if (!err.isNullOrBlank()) { onBubble(err); return }
        if (!text.isNullOrBlank()) {
            val clean = text.trim()
            val low = clean.lowercase().trim('.', '!', '?', ' ')
            val junk = setOf("thank you", "thanks for watching", "you", "bye", "amen", "okay", "ok", "yes", "yeah", "hmm")
            if (low in junk || low.length < 3) return
            onTranscript(clean)
        }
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

    private fun transcribeWav(wav: ByteArray, apiKey: String): Pair<String?, String?> {
        return try {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("model", "whisper-large-v3-turbo")
                .addFormDataPart("language", "en")
                .addFormDataPart("prompt", "Open camera, open YouTube, open Instagram, search, play, flip camera, go back, go home.")
                .addFormDataPart("response_format", "json")
                .addFormDataPart("file", "speech.wav", wav.toRequestBody("audio/wav".toMediaType()))
                .build()
            val req = Request.Builder()
                .url("https://api.groq.com/openai/v1/audio/transcriptions")
                .addHeader("Authorization", "Bearer $apiKey")
                .post(body).build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string() ?: ""
                if (!resp.isSuccessful) return@use Pair(null, "Groq STT ${resp.code}")
                val txt = JSONObject(raw).optString("text", "").trim()
                Pair(if (txt.length < 2) null else txt, null)
            }
        } catch (t: Throwable) { Pair(null, "Net: ${t.javaClass.simpleName}") }
    }
}

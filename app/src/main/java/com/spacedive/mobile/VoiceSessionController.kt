package com.spacedive.mobile

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import java.util.Locale

object VoiceSessionController {
    @Volatile var isRunning: Boolean = false
        private set

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speaker: VoiceSpeaker? = null
    private var groqEngine: GroqVoiceEngine? = null
    private var androidRecognizer: SpeechRecognizer? = null
    private var watchdogRunnable: Runnable? = null
    private var stateListener: ((Boolean) -> Unit)? = null

    fun setStateListener(listener: ((Boolean) -> Unit)?) { stateListener = listener }

    fun start(context: Context) {
        val appCtx = context.applicationContext
        if (isRunning) return
        val svc = SpaceDiveAccessibilityService.instance ?: return
        isRunning = true; svc.clearHistory(); stateListener?.invoke(true)
        if (speaker == null) speaker = VoiceSpeaker(appCtx)
        svc.overlay.showCursorWithBubble("Connecting…", autoHideBubbleMs = 1400L)
        val fgIntent = Intent(appCtx, MicForegroundService::class.java).apply { action = MicForegroundService.ACTION_START }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) appCtx.startForegroundService(fgIntent) else appCtx.startService(fgIntent)
    }

    fun onForegroundMicReady(appCtx: Context) {
        if (!isRunning) return
        val svc = SpaceDiveAccessibilityService.instance ?: return
        if (groqEngine != null || androidRecognizer != null) return
        svc.overlay.showCursorWithBubble("Let's ride!", autoHideBubbleMs = 1800L)
        if (Prefs.getGroqKey(appCtx).isNotBlank()) startGroqVoice(appCtx, svc) else startAndroidSpeech(appCtx, svc)
    }

    fun onForegroundStopped() { groqEngine?.stop(); groqEngine = null }

    fun stop(context: Context) {
        val appCtx = context.applicationContext
        isRunning = false; stateListener?.invoke(false)
        groqEngine?.stop(); groqEngine = null
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }; watchdogRunnable = null
        mainHandler.post { try { androidRecognizer?.destroy() } catch (_: Throwable) {}; androidRecognizer = null }
        speaker?.stop()
        SpaceDiveAccessibilityService.instance?.overlay?.hideAll()
        try { appCtx.startService(Intent(appCtx, MicForegroundService::class.java).apply { action = MicForegroundService.ACTION_STOP }) } catch (_: Throwable) {}
    }

    private fun startGroqVoice(appCtx: Context, svc: SpaceDiveAccessibilityService) {
        val engine = GroqVoiceEngine(
            context = appCtx,
            onHearing = { active ->
                svc.overlay.pulseHearing(active)
                if (active) svc.overlay.showCursorWithBubble("🎙 …", autoHideBubbleMs = 2000L)
            },
            onBubble = { msg -> svc.overlay.showCursorWithBubble(msg, autoHideBubbleMs = 3500L) },
            onTranscript = { text -> handleSpokenText(appCtx, svc, text) }
        )
        groqEngine = engine
        engine.start(isSpeakerActive = { speaker?.isSpeaking == true }, isBusy = { svc.isExecuting })
    }

    private fun startAndroidSpeech(appCtx: Context, svc: SpaceDiveAccessibilityService) {
        mainHandler.post {
            if (!isRunning) return@post
            if (!SpeechRecognizer.isRecognitionAvailable(appCtx)) {
                svc.overlay.showCursorWithBubble("Add Groq key in •••", autoHideBubbleMs = 3500L); return@post
            }
            try { androidRecognizer?.destroy() } catch (_: Throwable) {}
            val sr = SpeechRecognizer.createSpeechRecognizer(appCtx); androidRecognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {}
                override fun onBeginningOfSpeech() {
                    svc.overlay.pulseHearing(true)
                    svc.overlay.showCursorWithBubble("🎙 …", autoHideBubbleMs = 2000L)
                }
                override fun onRmsChanged(rmsdB: Float) {}
                override fun onBufferReceived(buffer: ByteArray?) {}
                override fun onEndOfSpeech() { svc.overlay.pulseHearing(false) }
                override fun onError(error: Int) { svc.overlay.pulseHearing(false); scheduleAndroidRestart(appCtx, svc, 700L) }
                override fun onResults(results: Bundle?) {
                    svc.overlay.pulseHearing(false)
                    val heard = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim() ?: ""
                    if (heard.isNotEmpty()) handleSpokenText(appCtx, svc, heard)
                    scheduleAndroidRestart(appCtx, svc, 900L)
                }
                override fun onPartialResults(partialResults: Bundle?) {}
                override fun onEvent(eventType: Int, params: Bundle?) {}
            })
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale("en", "IN").toLanguageTag())
            }
            sr.startListening(intent)
        }
    }

    private fun scheduleAndroidRestart(appCtx: Context, svc: SpaceDiveAccessibilityService, delayMs: Long) {
        watchdogRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (!isRunning) return@Runnable
            if (svc.isExecuting || speaker?.isSpeaking == true) scheduleAndroidRestart(appCtx, svc, 800L)
            else startAndroidSpeech(appCtx, svc)
        }
        watchdogRunnable = r; mainHandler.postDelayed(r, delayMs)
    }

    private fun handleSpokenText(appCtx: Context, svc: SpaceDiveAccessibilityService, text: String) {
        val clean = text.trim().trimEnd('.', '!', '?', ',')
        val lower = clean.lowercase()
        if (lower == "stop spacedive" || lower == "stop space dive" || lower == "stop session") { stop(appCtx); return }
        val cmd = if (Prefs.isDirectListen(appCtx)) extractWakeCommand(clean) ?: clean else extractWakeCommand(clean) ?: return
        svc.overlay.showCursorWithBubble("🎙 $cmd", autoHideBubbleMs = 1800L)
        svc.executeCommand(cmd, speaker)
    }

    private fun extractWakeCommand(raw: String): String? {
        val lower = raw.lowercase()
        for (w in listOf("hey spacedive", "hey space dive", "ok spacedive", "spacedive", "space dive")) {
            val idx = lower.indexOf(w)
            if (idx >= 0) {
                val rest = raw.substring((idx + w.length).coerceAtMost(raw.length)).trim(' ', ',', '.', ':', '!')
                return if (rest.isNotEmpty()) rest else null
            }
        }
        return null
    }
}

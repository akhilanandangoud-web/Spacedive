package com.spacedive.mobile

import android.content.Context
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale
import java.util.UUID

class VoiceSpeaker(private val context: Context) {
    private var tts: TextToSpeech? = null
    @Volatile var isReady: Boolean = false
        private set
    @Volatile var isSpeaking: Boolean = false
        private set

    init {
        try {
            tts = TextToSpeech(context.applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    isReady = true
                    applySavedVoice()
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) { isSpeaking = true }
                        override fun onDone(utteranceId: String?) { isSpeaking = false }
                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) { isSpeaking = false }
                    })
                }
            }
        } catch (_: Throwable) {}
    }

    fun applySavedVoice() {
        val engine = tts ?: return
        if (!isReady) return
        try {
            val savedName = Prefs.getVoiceName(context)
            val voices = getPrioritizedVoices()
            val match = voices.firstOrNull { it.name == savedName } ?: voices.firstOrNull()
            if (match != null) engine.voice = match else engine.language = Locale("en", "IN")
            when (Prefs.getTonePreset(context)) {
                "Deep" -> { engine.setPitch(0.82f); engine.setSpeechRate(0.95f) }
                "Bright" -> { engine.setPitch(1.18f); engine.setSpeechRate(1.05f) }
                "Fast" -> { engine.setPitch(1.02f); engine.setSpeechRate(1.25f) }
                else -> { engine.setPitch(1.0f); engine.setSpeechRate(1.02f) }
            }
        } catch (_: Throwable) {}
    }

    fun getPrioritizedVoices(): List<Voice> {
        val engine = tts ?: return emptyList()
        if (!isReady) return emptyList()
        return try {
            val all = engine.voices?.filter { !it.isNetworkConnectionRequired } ?: emptyList()
            val teIn = all.filter { it.locale.language.equals("te", true) }
            val enIn = all.filter { it.locale.language.equals("en", true) && it.locale.country.equals("IN", true) }
            val hiIn = all.filter { it.locale.language.equals("hi", true) }
            val enOther = all.filter { it.locale.language.equals("en", true) && !it.locale.country.equals("IN", true) }
            (teIn + enIn + hiIn + enOther).distinctBy { it.name }.take(25)
        } catch (_: Throwable) { emptyList() }
    }

    fun speak(text: String, force: Boolean = false) {
        if (!force && !Prefs.isSpokenReplies(context)) return
        val clean = text.trim()
        if (clean.isEmpty() || !isReady) return
        try {
            applySavedVoice()
            isSpeaking = true
            tts?.speak(clean, TextToSpeech.QUEUE_FLUSH, Bundle(), UUID.randomUUID().toString())
        } catch (_: Throwable) { isSpeaking = false }
    }

    fun stop() {
        try { tts?.stop() } catch (_: Throwable) {}
        isSpeaking = false
    }

    fun shutdown() {
        try { tts?.stop(); tts?.shutdown() } catch (_: Throwable) {}
        tts = null; isReady = false; isSpeaking = false
    }
}

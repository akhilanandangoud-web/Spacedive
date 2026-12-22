package com.spacedive.mobile

import android.content.Context

object Prefs {
    private const val NAME = "spacedive_prefs"
    private fun sp(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun getGroqApiKey(ctx: Context): String = sp(ctx).getString("groq_api_key", "") ?: ""
    fun setGroqApiKey(ctx: Context, key: String) { sp(ctx).edit().putString("groq_api_key", key.trim()).apply() }

    fun getApiKey(ctx: Context): String = sp(ctx).getString("api_key", "") ?: ""
    fun setApiKey(ctx: Context, key: String) { sp(ctx).edit().putString("api_key", key.trim()).apply() }

    fun getProvider(ctx: Context): String = sp(ctx).getString("provider", "groq") ?: "groq"
    fun setProvider(ctx: Context, provider: String) { sp(ctx).edit().putString("provider", provider).apply() }

    fun isGroqVoiceEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("groq_voice_enabled", true)
    fun setGroqVoiceEnabled(ctx: Context, enabled: Boolean) { sp(ctx).edit().putBoolean("groq_voice_enabled", enabled).apply() }

    fun getSpeed(ctx: Context): String = sp(ctx).getString("speed", "fast") ?: "fast"
    fun setSpeed(ctx: Context, speed: String) { sp(ctx).edit().putString("speed", speed).apply() }

    fun getVoiceLang(ctx: Context): String = sp(ctx).getString("voice_lang", "en-IN") ?: "en-IN"
    fun setVoiceLang(ctx: Context, lang: String) { sp(ctx).edit().putString("voice_lang", lang).apply() }

    fun getCustomInstructions(ctx: Context): String = sp(ctx).getString("custom_instructions", "") ?: ""
    fun setCustomInstructions(ctx: Context, text: String) { sp(ctx).edit().putString("custom_instructions", text.trim()).apply() }

    fun getTtsVoiceName(ctx: Context): String = sp(ctx).getString("tts_voice_name", "") ?: ""
    fun setTtsVoiceName(ctx: Context, name: String) { sp(ctx).edit().putString("tts_voice_name", name).apply() }

    fun getVoicePreset(ctx: Context): String = sp(ctx).getString("voice_preset", "Normal") ?: "Normal"
    fun setVoicePreset(ctx: Context, preset: String) { sp(ctx).edit().putString("voice_preset", preset).apply() }

    fun isHandsFreeEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("hands_free", true)
    fun setHandsFreeEnabled(ctx: Context, enabled: Boolean) { sp(ctx).edit().putBoolean("hands_free", enabled).apply() }

    fun getWakeWord(ctx: Context): String = sp(ctx).getString("wake_word", "spacedive") ?: "spacedive"
    fun setWakeWord(ctx: Context, word: String) { sp(ctx).edit().putString("wake_word", word.trim().lowercase()).apply() }

    fun isIgnoreMediaAudio(ctx: Context): Boolean = sp(ctx).getBoolean("ignore_media_audio", true)
    fun setIgnoreMediaAudio(ctx: Context, enabled: Boolean) { sp(ctx).edit().putBoolean("ignore_media_audio", enabled).apply() }

    fun isVoiceMatchEnabled(ctx: Context): Boolean = sp(ctx).getBoolean("voice_match_enabled", false)
    fun setVoiceMatchEnabled(ctx: Context, enabled: Boolean) { sp(ctx).edit().putBoolean("voice_match_enabled", enabled).apply() }

    fun getVoicePrint(ctx: Context): String = sp(ctx).getString("voice_print", "") ?: ""
    fun setVoicePrint(ctx: Context, data: String) { sp(ctx).edit().putString("voice_print", data).apply() }
}

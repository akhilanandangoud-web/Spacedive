package com.spacedive.mobile

import android.content.Context

object Prefs {
    private const val NAME = "spacedive_prefs"
    private fun sp(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun getApiKey(ctx: Context): String = sp(ctx).getString("api_key", "") ?: ""
    fun setApiKey(ctx: Context, key: String) { sp(ctx).edit().putString("api_key", key.trim()).apply() }

    fun getProvider(ctx: Context): String = sp(ctx).getString("provider", "gemini") ?: "gemini"
    fun setProvider(ctx: Context, provider: String) { sp(ctx).edit().putString("provider", provider).apply() }

    fun getSpeed(ctx: Context): String = sp(ctx).getString("speed", "fast") ?: "fast"
    fun setSpeed(ctx: Context, speed: String) { sp(ctx).edit().putString("speed", speed).apply() }

    fun getVoiceLang(ctx: Context): String = sp(ctx).getString("voice_lang", "en-IN") ?: "en-IN"
    fun setVoiceLang(ctx: Context, lang: String) { sp(ctx).edit().putString("voice_lang", lang).apply() }

    fun getVoiceName(ctx: Context): String = sp(ctx).getString("voice_name", "") ?: ""
    fun setVoiceName(ctx: Context, name: String) { sp(ctx).edit().putString("voice_name", name).apply() }

    fun getVoicePreset(ctx: Context): String = sp(ctx).getString("voice_preset", "Normal") ?: "Normal"
    fun setVoicePreset(ctx: Context, preset: String) { sp(ctx).edit().putString("voice_preset", preset).apply() }

    fun isHandsFree(ctx: Context): Boolean = sp(ctx).getBoolean("hands_free", true)
    fun setHandsFree(ctx: Context, enabled: Boolean) { sp(ctx).edit().putBoolean("hands_free", enabled).apply() }

    fun isPauseOnMedia(ctx: Context): Boolean = sp(ctx).getBoolean("pause_on_media", true)
    fun setPauseOnMedia(ctx: Context, enabled: Boolean) { sp(ctx).edit().putBoolean("pause_on_media", enabled).apply() }

    fun isVoiceMatchOnly(ctx: Context): Boolean = sp(ctx).getBoolean("voice_match_only", false)
    fun setVoiceMatchOnly(ctx: Context, enabled: Boolean) { sp(ctx).edit().putBoolean("voice_match_only", enabled).apply() }

    fun getVoicePrint(ctx: Context): FloatArray? {
        val raw = sp(ctx).getString("voice_print", "") ?: ""
        if (raw.isBlank()) return null
        val parts = raw.split(",").mapNotNull { it.toFloatOrNull() }
        return if (parts.size == 14) parts.toFloatArray() else null
    }

    fun setVoicePrint(ctx: Context, vec: FloatArray?) {
        val raw = vec?.joinToString(",") ?: ""
        sp(ctx).edit().putString("voice_print", raw).apply()
    }

    fun getWakeWord(ctx: Context): String = sp(ctx).getString("wake_word", "spacedive") ?: "spacedive"
    fun setWakeWord(ctx: Context, word: String) { sp(ctx).edit().putString("wake_word", word.trim()).apply() }

    fun getCustomInstructions(ctx: Context): String = sp(ctx).getString("custom_instructions", "") ?: ""
    fun setCustomInstructions(ctx: Context, text: String) { sp(ctx).edit().putString("custom_instructions", text.trim()).apply() }
}

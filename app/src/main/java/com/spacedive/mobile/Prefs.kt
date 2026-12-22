package com.spacedive.mobile

import android.content.Context

object Prefs {
    private const val NAME = "spacedive_prefs"
    private fun sp(ctx: Context) = ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    fun getProvider(ctx: Context): String = sp(ctx).getString("provider", "groq") ?: "groq"
    fun setProvider(ctx: Context, v: String) = sp(ctx).edit().putString("provider", v).apply()

    fun getGroqKey(ctx: Context): String = sp(ctx).getString("groq_key", "")?.trim() ?: ""
    fun setGroqKey(ctx: Context, v: String) = sp(ctx).edit().putString("groq_key", v.trim()).apply()

    fun getGeminiKey(ctx: Context): String = sp(ctx).getString("gemini_key", "")?.trim() ?: ""
    fun setGeminiKey(ctx: Context, v: String) = sp(ctx).edit().putString("gemini_key", v.trim()).apply()

    fun hasAnyKey(ctx: Context): Boolean = getGroqKey(ctx).isNotBlank() || getGeminiKey(ctx).isNotBlank()

    fun isDirectListen(ctx: Context): Boolean = sp(ctx).getBoolean("direct_listen", true)
    fun setDirectListen(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("direct_listen", v).apply()

    fun isYoutubeShield(ctx: Context): Boolean = sp(ctx).getBoolean("yt_shield", false)
    fun setYoutubeShield(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("yt_shield", v).apply()

    fun isVoiceMatch(ctx: Context): Boolean = sp(ctx).getBoolean("voice_match", false)
    fun setVoiceMatch(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("voice_match", v).apply()

    fun isSpokenReplies(ctx: Context): Boolean = sp(ctx).getBoolean("spoken_replies", true)
    fun setSpokenReplies(ctx: Context, v: Boolean) = sp(ctx).edit().putBoolean("spoken_replies", v).apply()

    fun getVoiceName(ctx: Context): String = sp(ctx).getString("voice_name", "") ?: ""
    fun setVoiceName(ctx: Context, v: String) = sp(ctx).edit().putString("voice_name", v).apply()

    fun getTonePreset(ctx: Context): String = sp(ctx).getString("tone_preset", "Normal") ?: "Normal"
    fun setTonePreset(ctx: Context, v: String) = sp(ctx).edit().putString("tone_preset", v).apply()

    fun getVoicePrint(ctx: Context): String = sp(ctx).getString("voice_print", "") ?: ""
    fun setVoicePrint(ctx: Context, v: String) = sp(ctx).edit().putString("voice_print", v).apply()
}

package com.spacedive.mobile

import android.content.Context

object Prefs {
    private const val NAME = "spacedive_prefs"

    fun getApiKey(ctx: Context): String =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("api_key", "") ?: ""

    fun setApiKey(ctx: Context, key: String) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString("api_key", key.trim()).apply()
    }

    fun getProvider(ctx: Context): String =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("provider", "gemini") ?: "gemini"

    fun setProvider(ctx: Context, provider: String) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString("provider", provider).apply()
    }

    fun getSpeed(ctx: Context): String =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("speed", "fast") ?: "fast"

    fun setSpeed(ctx: Context, speed: String) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString("speed", speed).apply()
    }

    fun getVoiceLang(ctx: Context): String =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("voice_lang", "en-IN") ?: "en-IN"

    fun setVoiceLang(ctx: Context, lang: String) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString("voice_lang", lang).apply()
    }

    fun isGuideMode(ctx: Context): Boolean =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getBoolean("guide_mode", false)

    fun setGuideMode(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putBoolean("guide_mode", enabled).apply()
    }

    fun getCustomInstructions(ctx: Context): String =
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).getString("custom_instructions", "") ?: ""

    fun setCustomInstructions(ctx: Context, text: String) {
        ctx.getSharedPreferences(NAME, Context.MODE_PRIVATE).edit().putString("custom_instructions", text.trim()).apply()
    }
}

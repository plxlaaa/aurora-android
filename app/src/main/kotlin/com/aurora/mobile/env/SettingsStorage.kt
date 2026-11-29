package com.aurora.mobile.env

import android.content.Context

/**
 * App-local settings storage (SharedPreferences). The configuration lives
 * on the Android side — the Ubuntu backend is a driven execution engine
 * that receives these values as environment variables on every start.
 * Settings are readable/writable before the backend exists at all.
 */
object SettingsStorage {

    private const val PREFS = "settings"

    const val DEFAULT_BASE_URL = "https://api.openai.com/v1"
    const val DEFAULT_MODEL = "gpt-4o-mini"

    fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    data class LlmSettings(
        val baseUrl: String,
        val model: String,
        val apiKey: String,
        val maxSteps: Int,
    )

    fun load(ctx: Context): LlmSettings = LlmSettings(
        baseUrl = prefs(ctx).getString("base_url", DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL,
        model = prefs(ctx).getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL,
        apiKey = prefs(ctx).getString("api_key", "") ?: "",
        maxSteps = prefs(ctx).getInt("max_steps", 16),
    )

    fun save(ctx: Context, s: LlmSettings) {
        prefs(ctx).edit()
            .putString("base_url", s.baseUrl.trim())
            .putString("model", s.model.trim())
            .putString("api_key", s.apiKey.trim())
            .putInt("max_steps", s.maxSteps)
            .apply()
    }

    fun hasApiKey(ctx: Context): Boolean =
        (prefs(ctx).getString("api_key", "") ?: "").isNotBlank()
}

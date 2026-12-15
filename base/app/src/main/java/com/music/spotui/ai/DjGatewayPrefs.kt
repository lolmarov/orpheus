package com.music.spotui.ai

import android.content.Context
import app.myspoti.engine.BuildConfig

/** Optional secret-free configuration for the read-only ListenBrainz DJ gateway (strictly disabled by default). */
internal object DjGatewayPrefs {
    const val PREFS_NAME = "orpheus_dj_gateway"
    const val KEY_ENABLED = "gateway_enabled"
    const val KEY_BASE_URL = "gateway_base_url"

    @Volatile
    var client = ListenBrainzGatewayClient.disabled()
        private set

    fun reload(context: Context) {
        client = if (isEnabled(context)) ListenBrainzGatewayClient(baseUrl = baseUrl(context))
        else ListenBrainzGatewayClient.disabled()
    }

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getBoolean(KEY_ENABLED, false)

    val allowCustom = BuildConfig.APPLICATION_ID.endsWith(".dev") && BuildConfig.DJ_GATEWAY_URL.isBlank()

    fun resolveUrl(preset: String, saved: String, allowCustom: Boolean): String {
        val raw = if (preset.isBlank() && allowCustom) saved else preset
        return ListenBrainzGatewayClient.validateHttpsBaseUrl(raw).orEmpty()
    }

    fun baseUrl(context: Context): String = resolveUrl(
        BuildConfig.DJ_GATEWAY_URL,
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_BASE_URL, "").orEmpty(),
        allowCustom,
    )

    fun save(context: Context, enabled: Boolean, rawUrl: String): Boolean {
        val clean = resolveUrl(BuildConfig.DJ_GATEWAY_URL, rawUrl, allowCustom)
        if (enabled && clean.isEmpty()) return false
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putString(KEY_BASE_URL, clean)
            .apply()
        reload(context)
        return true
    }
}

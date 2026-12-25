package com.music.spotui.update

import android.content.Context

interface UpdatePrefsStore {
    var lastCheckAtMs: Long
    var etag: String
    var cachedReleaseJson: String
    var snoozedUntilMs: Long
    var skippedVersionCode: Int
    var sheetShownForCode: Int
    var lastInstalledVersionCode: Int
    var installedReleaseJson: String
    var whatsNewDismissedForCode: Int
}

class SharedPreferencesUpdateStore(context: Context) : UpdatePrefsStore {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var lastCheckAtMs: Long
        get() = prefs.getLong(KEY_LAST_CHECK_AT, 0L)
        set(value) { prefs.edit().putLong(KEY_LAST_CHECK_AT, value).apply() }

    override var etag: String
        get() = prefs.getString(KEY_ETAG, "").orEmpty()
        set(value) { prefs.edit().putString(KEY_ETAG, value).apply() }

    override var cachedReleaseJson: String
        get() = prefs.getString(KEY_CACHED_RELEASE, "").orEmpty()
        set(value) { prefs.edit().putString(KEY_CACHED_RELEASE, value).apply() }

    override var snoozedUntilMs: Long
        get() = prefs.getLong(KEY_SNOOZED_UNTIL, 0L)
        set(value) { prefs.edit().putLong(KEY_SNOOZED_UNTIL, value).apply() }

    override var skippedVersionCode: Int
        get() = prefs.getInt(KEY_SKIPPED_CODE, 0)
        set(value) { prefs.edit().putInt(KEY_SKIPPED_CODE, value).apply() }

    override var sheetShownForCode: Int
        get() = prefs.getInt(KEY_SHEET_SHOWN_CODE, 0)
        set(value) { prefs.edit().putInt(KEY_SHEET_SHOWN_CODE, value).apply() }

    override var lastInstalledVersionCode: Int
        get() = prefs.getInt(KEY_LAST_INSTALLED_CODE, 0)
        set(value) { prefs.edit().putInt(KEY_LAST_INSTALLED_CODE, value).apply() }

    override var installedReleaseJson: String
        get() = prefs.getString(KEY_INSTALLED_RELEASE, "").orEmpty()
        set(value) { prefs.edit().putString(KEY_INSTALLED_RELEASE, value).apply() }

    override var whatsNewDismissedForCode: Int
        get() = prefs.getInt(KEY_WHATS_NEW_DISMISSED_CODE, 0)
        set(value) { prefs.edit().putInt(KEY_WHATS_NEW_DISMISSED_CODE, value).apply() }

    companion object {
        private const val PREFS_NAME = "orpheus_app_update_prefs"
        private const val KEY_LAST_CHECK_AT = "last_check_at_ms"
        private const val KEY_ETAG = "etag"
        private const val KEY_CACHED_RELEASE = "cached_release_json"
        private const val KEY_SNOOZED_UNTIL = "snoozed_until_ms"
        private const val KEY_SKIPPED_CODE = "skipped_version_code"
        private const val KEY_SHEET_SHOWN_CODE = "sheet_shown_for_code"
        private const val KEY_LAST_INSTALLED_CODE = "last_installed_version_code"
        private const val KEY_INSTALLED_RELEASE = "installed_release_json"
        private const val KEY_WHATS_NEW_DISMISSED_CODE = "whats_new_dismissed_for_code"
    }
}

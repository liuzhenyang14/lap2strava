package com.personal.onelapsync.data.store

import android.content.Context
import com.personal.onelapsync.data.model.AppSettings

/**
 * Lightweight local persistence for personal use.
 * Stores settings, Strava OAuth tokens, and synced activity keys to prevent duplicates.
 */
class SyncStore(context: Context) {
    private val prefs = context.getSharedPreferences("onelap_strava_sync", Context.MODE_PRIVATE)

    fun loadSettings(): AppSettings = AppSettings(
        onelapAccount = prefs.getString(KEY_ONELAP_ACCOUNT, "") ?: "",
        onelapPassword = prefs.getString(KEY_ONELAP_PASSWORD, "") ?: "",
        onelapApiKey = prefs.getString(KEY_ONELAP_API_KEY, "")
            .takeIf { !it.isNullOrBlank() }
            ?: AppSettings.DEFAULT_ONELAP_API_KEY,
        stravaClientId = prefs.getString(KEY_STRAVA_CLIENT_ID, "") ?: "",
        stravaClientSecret = prefs.getString(KEY_STRAVA_CLIENT_SECRET, "") ?: "",
        stravaAccessToken = prefs.getString(KEY_STRAVA_ACCESS_TOKEN, "") ?: "",
        stravaRefreshToken = prefs.getString(KEY_STRAVA_REFRESH_TOKEN, "") ?: "",
        stravaExpiresAt = prefs.getLong(KEY_STRAVA_EXPIRES_AT, 0L),
        autoSyncEnabled = prefs.getBoolean(KEY_AUTO_SYNC, false)
    )

    fun saveAccountSettings(
        onelapAccount: String,
        onelapPassword: String,
        onelapApiKey: String,
        stravaClientId: String,
        stravaClientSecret: String
    ) {
        prefs.edit()
            .putString(KEY_ONELAP_ACCOUNT, onelapAccount.trim())
            .putString(KEY_ONELAP_PASSWORD, onelapPassword)
            .putString(KEY_ONELAP_API_KEY, onelapApiKey.trim())
            .putString(KEY_STRAVA_CLIENT_ID, stravaClientId.trim())
            .putString(KEY_STRAVA_CLIENT_SECRET, stravaClientSecret.trim())
            .apply()
    }

    fun saveStravaTokens(accessToken: String, refreshToken: String, expiresAt: Long) {
        prefs.edit()
            .putString(KEY_STRAVA_ACCESS_TOKEN, accessToken)
            .putString(KEY_STRAVA_REFRESH_TOKEN, refreshToken)
            .putLong(KEY_STRAVA_EXPIRES_AT, expiresAt)
            .apply()
    }

    fun clearStravaTokens() {
        prefs.edit()
            .remove(KEY_STRAVA_ACCESS_TOKEN)
            .remove(KEY_STRAVA_REFRESH_TOKEN)
            .remove(KEY_STRAVA_EXPIRES_AT)
            .apply()
    }

    fun setAutoSyncEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_SYNC, enabled).apply()
    }

    fun getSyncedKeys(): Set<String> =
        prefs.getStringSet(KEY_SYNCED_KEYS, emptySet())?.toSet() ?: emptySet()

    fun markSynced(key: String) {
        val updated = getSyncedKeys().toMutableSet()
        updated.add(key)
        prefs.edit().putStringSet(KEY_SYNCED_KEYS, updated).apply()
    }

    companion object {
        private const val KEY_ONELAP_ACCOUNT = "onelap_account"
        private const val KEY_ONELAP_PASSWORD = "onelap_password"
        private const val KEY_ONELAP_API_KEY = "onelap_api_key"
        private const val KEY_STRAVA_CLIENT_ID = "strava_client_id"
        private const val KEY_STRAVA_CLIENT_SECRET = "strava_client_secret"
        private const val KEY_STRAVA_ACCESS_TOKEN = "strava_access_token"
        private const val KEY_STRAVA_REFRESH_TOKEN = "strava_refresh_token"
        private const val KEY_STRAVA_EXPIRES_AT = "strava_expires_at"
        private const val KEY_AUTO_SYNC = "auto_sync"
        private const val KEY_SYNCED_KEYS = "synced_keys"
    }
}

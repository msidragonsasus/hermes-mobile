package com.m57.hermescontrol.openresearch

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKeys

internal data class OpenResearchConfig(
    val url: String = "",
    val desktopMode: Boolean = false,
)

/**
 * Isolated per-app Keystore-backed settings for the temporary OpenResearch host.
 * Excluded from Android Auto Backup and device transfer.
 */
internal class OpenResearchStore(
    context: Context,
) {
    private val appContext = context.applicationContext

    @Suppress("DEPRECATION")
    private val prefs: SharedPreferences? =
        runCatching {
            EncryptedSharedPreferences.create(
                PREFS_NAME,
                MasterKeys.getOrCreate(MasterKeys.AES256_GCM_SPEC),
                appContext,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        }.getOrNull()

    fun load(): OpenResearchConfig {
        val storage = prefs ?: return OpenResearchConfig()
        return OpenResearchConfig(
            url = storage.getString(KEY_URL, "").orEmpty(),
            desktopMode = storage.getBoolean(KEY_DESKTOP_MODE, false),
        )
    }

    fun saveUrl(url: String): Boolean {
        val storage = prefs ?: return false
        return storage.edit().putString(KEY_URL, url).commit()
    }

    fun saveDesktopMode(enabled: Boolean): Boolean {
        val storage = prefs ?: return false
        return storage.edit().putBoolean(KEY_DESKTOP_MODE, enabled).commit()
    }

    fun clearUrl(): Boolean {
        val storage = prefs ?: return false
        return storage.edit().remove(KEY_URL).commit()
    }

    companion object {
        const val PREFS_NAME = "hermes_openresearch_prefs"
        private const val KEY_URL = "endpoint_url"
        private const val KEY_DESKTOP_MODE = "desktop_mode"
    }
}

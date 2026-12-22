package com.onetapmanager.app.data

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

class PrefsStore(context: Context) {

    private val masterKey = MasterKey.Builder(context)
        .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
        .build()

    private val prefs: SharedPreferences = EncryptedSharedPreferences.create(
        context,
        "onetap_prefs",
        masterKey,
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
    )

    fun getEmail(): String? = prefs.getString(KEY_EMAIL, null)
    fun setEmail(email: String) = prefs.edit().putString(KEY_EMAIL, email).apply()

    fun getToken(): String? = prefs.getString(KEY_TOKEN, null)
    fun setToken(token: String) = prefs.edit().putString(KEY_TOKEN, token).apply()

    fun isRemembered(): Boolean = prefs.getBoolean(KEY_REMEMBER, false)
    fun setRemembered(value: Boolean) = prefs.edit().putBoolean(KEY_REMEMBER, value).apply()

    fun getTheme(): String = prefs.getString(KEY_THEME, "system") ?: "system"
    fun setTheme(theme: String) = prefs.edit().putString(KEY_THEME, theme).apply()

    fun clear() = prefs.edit().clear().apply()

    companion object {
        private const val KEY_EMAIL = "email"
        private const val KEY_TOKEN = "token"
        private const val KEY_REMEMBER = "remember_device"
        private const val KEY_THEME = "theme"
    }
}

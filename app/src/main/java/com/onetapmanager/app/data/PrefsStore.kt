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

    // Auth
    fun getEmail(): String? = prefs.getString(KEY_EMAIL, null)
    fun setEmail(email: String) = prefs.edit().putString(KEY_EMAIL, email).apply()

    fun getToken(): String? = prefs.getString(KEY_TOKEN, null)
    fun setToken(token: String) = prefs.edit().putString(KEY_TOKEN, token).apply()

    fun isRemembered(): Boolean = prefs.getBoolean(KEY_REMEMBER, false)
    fun setRemembered(value: Boolean) = prefs.edit().putBoolean(KEY_REMEMBER, value).apply()

    // Plan
    fun getPlan(): String = prefs.getString(KEY_PLAN, "free") ?: "free"
    fun setPlan(plan: String) = prefs.edit().putString(KEY_PLAN, plan).apply()

    // Theme
    fun getTheme(): String = prefs.getString(KEY_THEME, "system") ?: "system"
    fun setTheme(theme: String) = prefs.edit().putString(KEY_THEME, theme).apply()

    // Supabase config (user enters in Account settings)
    fun getSupabaseUrl(): String? = prefs.getString(KEY_SB_URL, null)
    fun setSupabaseUrl(url: String) = prefs.edit().putString(KEY_SB_URL, url).apply()

    fun getSupabaseKey(): String? = prefs.getString(KEY_SB_KEY, null)
    fun setSupabaseKey(key: String) = prefs.edit().putString(KEY_SB_KEY, key).apply()

    fun isSupabaseConfigured(): Boolean =
        !getSupabaseUrl().isNullOrBlank() && !getSupabaseKey().isNullOrBlank()

    fun clear() {
        val sbUrl = getSupabaseUrl()
        val sbKey = getSupabaseKey()
        prefs.edit().clear().apply()
        // Keep Supabase config across logout
        sbUrl?.let { setSupabaseUrl(it) }
        sbKey?.let { setSupabaseKey(it) }
    }

    companion object {
        private const val KEY_EMAIL = "email"
        private const val KEY_TOKEN = "token"
        private const val KEY_REMEMBER = "remember_device"
        private const val KEY_PLAN = "plan"
        private const val KEY_THEME = "theme"
        private const val KEY_SB_URL = "supabase_url"
        private const val KEY_SB_KEY = "supabase_key"
    }
}

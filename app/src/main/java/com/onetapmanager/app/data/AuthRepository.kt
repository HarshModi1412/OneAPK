package com.onetapmanager.app.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class AuthRepository(private val prefs: PrefsStore) {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    fun isLoggedIn(): Boolean {
        return prefs.getToken() != null && prefs.isRemembered()
    }

    fun getEmail(): String? = prefs.getEmail()

    suspend fun login(
        email: String,
        password: String,
        rememberDevice: Boolean,
        serverUrl: String = DEFAULT_SERVER
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val body = FormBody.Builder()
                .add("email", email.trim().lowercase())
                .add("password", password)
                .build()

            val request = Request.Builder()
                .url("$serverUrl/api/login")
                .post(body)
                .build()

            val response = client.newCall(request).execute()
            val json = response.body?.string() ?: ""
            val obj = JSONObject(json)

            if (response.isSuccessful && obj.optBoolean("ok", false)) {
                val token = obj.optString("token", "")
                if (token.isBlank()) {
                    return@withContext Result.failure(Exception("No token in response"))
                }
                prefs.setEmail(email.trim().lowercase())
                prefs.setToken(token)
                prefs.setRemembered(rememberDevice)
                Result.success(token)
            } else {
                val error = obj.optString("detail", "Login failed")
                Result.failure(Exception(error))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun logout() {
        prefs.clear()
    }

    companion object {
        const val DEFAULT_SERVER = "https://smart-helper.onrender.com"
    }
}

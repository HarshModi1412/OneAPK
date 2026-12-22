package com.onetapmanager.app.data

import com.onetapmanager.app.bridge.PythonBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AuthRepository(private val prefs: PrefsStore) {

    fun isLoggedIn(): Boolean {
        return prefs.getEmail() != null && prefs.isRemembered()
    }

    fun getEmail(): String? = prefs.getEmail()

    suspend fun login(
        email: String,
        password: String,
        rememberDevice: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val cleanEmail = email.trim().lowercase()
            val ok = PythonBridge.localLogin(cleanEmail, password)

            if (ok) {
                prefs.setEmail(cleanEmail)
                prefs.setToken("local")
                prefs.setRemembered(rememberDevice)
                Result.success("local")
            } else {
                Result.failure(Exception("Invalid email or password"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    suspend fun register(
        email: String,
        password: String,
        rememberDevice: Boolean
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val cleanEmail = email.trim().lowercase()
            val ok = PythonBridge.localRegister(cleanEmail, password)

            if (ok) {
                prefs.setEmail(cleanEmail)
                prefs.setToken("local")
                prefs.setRemembered(rememberDevice)
                Result.success("local")
            } else {
                Result.failure(Exception("Account already exists"))
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun logout() {
        prefs.clear()
    }
}

package com.onetapmanager.app.ui.login

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.onetapmanager.app.data.AuthRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class LoginViewModel(private val auth: AuthRepository) : ViewModel() {

    val email = MutableStateFlow("")
    val password = MutableStateFlow("")
    val rememberDevice = MutableStateFlow(true)

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _loginSuccess = MutableStateFlow(false)
    val loginSuccess: StateFlow<Boolean> = _loginSuccess.asStateFlow()

    fun onLogin() {
        if (email.value.isBlank() || password.value.isBlank()) {
            _error.value = "Email and password are required"
            return
        }

        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null

            val result = auth.login(
                email = email.value,
                password = password.value,
                rememberDevice = rememberDevice.value
            )

            result.fold(
                onSuccess = { _loginSuccess.value = true },
                onFailure = { _error.value = it.message ?: "Login failed" }
            )
            _isLoading.value = false
        }
    }

    fun onRegister() {
        if (email.value.isBlank() || password.value.isBlank()) {
            _error.value = "Email and password are required"
            return
        }

        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null

            val result = auth.register(
                email = email.value,
                password = password.value,
                rememberDevice = rememberDevice.value
            )

            result.fold(
                onSuccess = { _loginSuccess.value = true },
                onFailure = { _error.value = it.message ?: "Registration failed" }
            )
            _isLoading.value = false
        }
    }

    class Factory(private val auth: AuthRepository) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return LoginViewModel(auth) as T
        }
    }
}

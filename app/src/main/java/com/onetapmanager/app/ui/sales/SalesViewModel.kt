package com.onetapmanager.app.ui.sales

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.onetapmanager.app.bridge.PythonBridge
import com.onetapmanager.app.bridge.SalesResult
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class SalesViewModel(private val email: String) : ViewModel() {

    private val _salesResult = MutableStateFlow<SalesResult?>(null)
    val salesResult: StateFlow<SalesResult?> = _salesResult.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    init {
        load()
    }

    fun load() {
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                _salesResult.value = PythonBridge.salesAnalytics(email)
                if (_salesResult.value == null) {
                    _error.value = "No sales data yet. Import a CSV to see analytics."
                }
            } catch (e: Exception) {
                _error.value = e.message ?: "Failed to load analytics"
            } finally {
                _isLoading.value = false
            }
        }
    }

    class Factory(private val email: String) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SalesViewModel(email) as T
        }
    }
}

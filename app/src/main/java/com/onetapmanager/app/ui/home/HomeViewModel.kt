package com.onetapmanager.app.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.onetapmanager.app.bridge.DataStatus
import com.onetapmanager.app.bridge.EmptyState
import com.onetapmanager.app.bridge.PythonBridge
import com.onetapmanager.app.bridge.TodayItem
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class HomeViewModel(private val email: String) : ViewModel() {

    private val _todayItems = MutableStateFlow<List<TodayItem>>(emptyList())
    val todayItems: StateFlow<List<TodayItem>> = _todayItems.asStateFlow()

    private val _emptyState = MutableStateFlow<EmptyState?>(null)
    val emptyState: StateFlow<EmptyState?> = _emptyState.asStateFlow()

    private val _dataStatus = MutableStateFlow<DataStatus?>(null)
    val dataStatus: StateFlow<DataStatus?> = _dataStatus.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    val error: StateFlow<String?> = _error.asStateFlow()

    init {
        loadHome()
    }

    fun loadHome() {
        viewModelScope.launch {
            _isLoading.value = true
            _error.value = null
            try {
                val status = PythonBridge.dataStatus(email)
                _dataStatus.value = status

                val items = PythonBridge.todayBuild(email, 4)
                _todayItems.value = items

                if (items.isEmpty()) {
                    _emptyState.value = PythonBridge.todayEmptyState(email)
                } else {
                    _emptyState.value = null
                }
            } catch (e: Exception) {
                _error.value = e.message ?: "Failed to load"
            } finally {
                _isLoading.value = false
            }
        }
    }

    fun refresh() {
        loadHome()
    }

    class Factory(private val email: String) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return HomeViewModel(email) as T
        }
    }
}

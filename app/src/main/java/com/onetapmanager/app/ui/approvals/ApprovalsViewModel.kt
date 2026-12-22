package com.onetapmanager.app.ui.approvals

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.onetapmanager.app.bridge.InsightItem
import com.onetapmanager.app.bridge.PythonBridge
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class ApprovalsViewModel(private val email: String) : ViewModel() {

    private val _insights = MutableStateFlow<List<InsightItem>>(emptyList())
    val insights: StateFlow<List<InsightItem>> = _insights.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    init {
        loadInsights()
    }

    private fun loadInsights() {
        viewModelScope.launch {
            _isLoading.value = true
            try {
                val items = PythonBridge.buildInsights(email)
                _insights.value = items.filter { it.status == "pending" }
            } catch (_: Exception) {
                _insights.value = emptyList()
            }
            _isLoading.value = false
        }
    }

    fun approve(id: String) {
        _insights.value = _insights.value.filter { it.id != id }
    }

    fun dismiss(id: String) {
        _insights.value = _insights.value.filter { it.id != id }
    }

    fun later(id: String) {
        val current = _insights.value.toMutableList()
        val item = current.find { it.id == id } ?: return
        current.remove(item)
        current.add(item)
        _insights.value = current
    }

    class Factory(private val email: String) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ApprovalsViewModel(email) as T
        }
    }
}

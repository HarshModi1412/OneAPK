package com.onetapmanager.app.ui.`import`

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.onetapmanager.app.bridge.ImportResult
import com.onetapmanager.app.bridge.PythonBridge
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

sealed class ImportState {
    data object Idle : ImportState()
    data object Importing : ImportState()
    data class Success(val rows: Int) : ImportState()
    data class Error(val message: String) : ImportState()
}

class ImportViewModel(
    private val email: String,
    private val context: Context
) : ViewModel() {

    private val _state = MutableStateFlow<ImportState>(ImportState.Idle)
    val state: StateFlow<ImportState> = _state.asStateFlow()

    fun importFile(uri: Uri) {
        viewModelScope.launch {
            _state.value = ImportState.Importing
            try {
                val tempFile = copyToTemp(uri)
                if (tempFile == null) {
                    _state.value = ImportState.Error("Could not read the file")
                    return@launch
                }

                val result: ImportResult = PythonBridge.importCsv(email, tempFile.absolutePath)

                tempFile.delete()

                if (result.success) {
                    _state.value = ImportState.Success(result.rows)
                } else {
                    _state.value = ImportState.Error(result.error ?: "Import failed")
                }
            } catch (e: Exception) {
                _state.value = ImportState.Error(e.message ?: "Import failed")
            }
        }
    }

    fun reset() {
        _state.value = ImportState.Idle
    }

    private suspend fun copyToTemp(uri: Uri): File? = withContext(Dispatchers.IO) {
        try {
            val tempFile = File(context.cacheDir, "import_${System.currentTimeMillis()}.csv")
            context.contentResolver.openInputStream(uri)?.use { input ->
                tempFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            tempFile
        } catch (_: Exception) {
            null
        }
    }

    class Factory(
        private val email: String,
        private val context: Context
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return ImportViewModel(email, context) as T
        }
    }
}

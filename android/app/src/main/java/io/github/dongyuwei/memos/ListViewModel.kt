package io.github.dongyuwei.memos

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class ListState(
    val memos: List<Memo> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
)

class ListViewModel : ViewModel() {
    private val _state = MutableStateFlow(ListState())
    val state: StateFlow<ListState> = _state

    /** Loads memos, newest first. */
    fun load(settings: Settings, onError: (String) -> Unit) {
        val server = settings.server ?: return
        val token = settings.token ?: return
        _state.update { it.copy(loading = true, error = null) }
        viewModelScope.launch {
            try {
                val memos = withContext(Dispatchers.IO) { MemosApi(server, token).list() }
                    .sortedByDescending { it.updateTime }
                _state.update { it.copy(memos = memos, loading = false) }
            } catch (e: Exception) {
                _state.update { it.copy(loading = false, error = "加载失败：${e.message}") }
                onError("加载失败：${e.message}")
            }
        }
    }
}
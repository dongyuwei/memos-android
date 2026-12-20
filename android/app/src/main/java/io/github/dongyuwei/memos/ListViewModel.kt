package io.github.dongyuwei.memos

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

data class ListState(
    val rows: List<LocalMemo> = emptyList(),
    val busy: Boolean = false,
    val error: String? = null,
)

sealed interface SaveResult {
    data class Saved(val memo: Memo) : SaveResult
    /** 删除成功（没有 memo 可带）。 */
    data object Deleted : SaveResult
    /** Server unreachable: kept locally, uploads on next manual sync. */
    data object DraftSaved : SaveResult
    data class Failed(val message: String) : SaveResult
}

class ListViewModel : ViewModel() {
    private val _state = MutableStateFlow(ListState())
    val state: StateFlow<ListState> = _state
    private var booted = false

    private fun api(settings: Settings) = MemosApi(settings.server!!, settings.token!!)

    private fun emit(store: MemoStore, error: String? = null) =
        _state.update { it.copy(rows = store.list(), busy = false, error = error) }

    /** First launch of the list screen: pull the 20 newest, fall back to cache. */
    fun boot(store: MemoStore, settings: Settings) {
        if (booted) return
        booted = true
        refresh(store, settings)
    }

    /** Pull the newest 20 from the server into the cache. */
    fun refresh(store: MemoStore, settings: Settings) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            try {
                withContext(Dispatchers.IO) {
                    api(settings).list(pageSize = 20).memos.forEach { store.upsert(it) }
                }
            } catch (e: Exception) {
                emit(store, "刷新失败，显示本地缓存：${e.message}")
                return@launch
            }
            emit(store)
        }
    }

    /** Manual sync: push pending drafts, then pull everything into the cache. */
    fun syncAll(store: MemoStore, settings: Settings) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            try {
                withContext(Dispatchers.IO) {
                    val api = api(settings)
                    store.drafts().forEach { local ->
                        if (local.id.startsWith("local_")) {
                            store.adoptAfterCreate(local.id, api.create(local.memo.content))
                        } else {
                            store.upsert(api.update(local.id, local.memo.content))
                        }
                    }
                    var token: String? = null
                    do {
                        val resp = api.list(pageSize = 200, pageToken = token)
                        resp.memos.forEach { store.upsert(it) }
                        token = resp.nextPageToken.ifEmpty { null }
                    } while (token != null)
                }
            } catch (e: Exception) {
                emit(store, "同步失败（本地内容保留）：${e.message}")
                return@launch
            }
            emit(store)
        }
    }

    fun save(
        store: MemoStore,
        settings: Settings,
        existing: LocalMemo?,
        content: String,
        onResult: (SaveResult) -> Unit,
    ) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val result = withContext(Dispatchers.IO) {
                try {
                    val api = api(settings)
                    val memo = when {
                        existing == null -> api.create(content)
                        existing.isDraft && existing.id.startsWith("local_") -> api.create(content)
                        else -> api.update(existing.id, content)
                    }
                    if (existing != null && existing.isDraft && existing.id.startsWith("local_")) {
                        store.adoptAfterCreate(existing.id, memo)
                    } else {
                        store.upsert(memo)
                    }
                    SaveResult.Saved(memo)
                } catch (e: IOException) {
                    // Trust boundary: only network failures become drafts; a
                    // server rejection (ApiException) must surface instead.
                    if (existing == null) store.insertDraft(content)
                    else store.saveOfflineDraft(existing.id, content)
                    SaveResult.DraftSaved
                } catch (e: ApiException) {
                    SaveResult.Failed(e.message ?: "保存失败")
                } catch (e: Exception) {
                    SaveResult.Failed(e.message ?: "保存失败")
                }
            }
            emit(store)
            onResult(result)
        }
    }

    fun delete(store: MemoStore, settings: Settings, local: LocalMemo, onResult: (SaveResult) -> Unit) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            val result = withContext(Dispatchers.IO) {
                if (local.isDraft) {
                    store.deleteLocal(local.id)
                    SaveResult.Deleted
                } else {
                    try {
                        api(settings).delete(local.id)
                        store.deleteLocal(local.id)
                        SaveResult.Deleted
                    } catch (e: IOException) {
                        SaveResult.Failed("删除需要联网")
                    } catch (e: Exception) {
                        SaveResult.Failed(e.message ?: "删除失败")
                    }
                }
            }
            emit(store)
            onResult(result)
        }
    }
}
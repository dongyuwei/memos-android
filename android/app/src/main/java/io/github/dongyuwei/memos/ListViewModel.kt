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

    // 主备地址列表：一次操作内一个实例，切换后粘住备用地址（分页同步不每页重付超时）。
    private fun api(settings: Settings) = MemosApi(settings.servers, settings.token!!)

    private fun emit(store: MemoStore, error: String? = null) =
        _state.update { it.copy(rows = store.list(), busy = false, error = error) }

    /** 推本地草稿：local_ → POST 创建并换服务器 id；服务器 id → PATCH。快速/全量同步共用。 */
    private fun pushDrafts(store: MemoStore, api: MemosApi) {
        store.drafts().forEach { local ->
            if (local.id.startsWith("local_")) {
                // 评论草稿带 parent，创建时必须一起带上（parent 之后不可改）。
                store.adoptAfterCreate(
                    local.id,
                    api.create(local.memo.content, local.memo.parent.ifEmpty { null }),
                )
            } else {
                store.upsert(api.update(local.id, local.memo.content))
            }
        }
    }

    /** 拉最新 pageSize 条入缓存。不带 filter：评论也是 memo，也要一并缓存。 */
    private fun pullRecent(store: MemoStore, api: MemosApi, pageSize: Int = 20) {
        val resp = api.list(pageSize = pageSize, filter = null)
        store.upsertAll(resp.memos)
        // A short response means we hold the whole list, so synced rows missing from it
        // were deleted server-side. A full page can't tell deleted from merely older than
        // the window — 同步 does.
        if (resp.memos.size < pageSize) store.pruneSyncedMissing(resp.memos.map { it.id })
    }

    /** 快速同步：推草稿 + 拉最新 20 条。轻量快速，但不对账全量——服务器侧的删除仍需“同步”。 */
    fun quickSync(store: MemoStore, settings: Settings) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            try {
                withContext(Dispatchers.IO) {
                    // 同一个实例：主地址挂掉时推草稿就已完成切换，拉取直接粘住备用地址。
                    val api = api(settings)
                    pushDrafts(store, api)
                    pullRecent(store, api)
                }
            } catch (e: Exception) {
                emit(store, "快速同步失败（本地内容保留）：${e.message}")
                return@launch
            }
            emit(store)
        }
    }

    /** First launch of the list screen: render the local cache right away, then pull the 20 newest. */
    fun boot(store: MemoStore, settings: Settings) {
        if (booted) return
        booted = true
        emit(store) // 先显示本地缓存，不等网络；刷新失败时这些行也保留
        refresh(store, settings)
    }

    /** Pull the newest 20 from the server into the cache. */
    fun refresh(store: MemoStore, settings: Settings) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            try {
                withContext(Dispatchers.IO) {
                    pullRecent(store, api(settings))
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
                    pushDrafts(store, api)
                    val all = mutableListOf<Memo>()
                    var token: String? = null
                    do {
                        // 1000 = 服务端 MaxPageSize（多要会被钳制）：2233 条 12 请求 → 3，
                        // 高 RTT 网络下省的是往返次数。
                        // filter = null: comments are memos too and get cached,
                        // so the prune below sees every row the server has.
                        val resp = api.list(pageSize = 1000, pageToken = token, filter = null)
                        all += resp.memos
                        token = resp.nextPageToken.ifEmpty { null }
                    } while (token != null)
                    // One transaction for the whole batch: ~7x faster writes than per-row
                    // autocommit (bench: 2233 rows, 1.9s → 0.27s). Fetch stays outside the
                    // transaction; prune runs as its own tiny transaction afterwards.
                    store.upsertAll(all)
                    // Full list pulled: prune rows deleted on the server since last sync.
                    store.pruneSyncedMissing(all.map { it.id })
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
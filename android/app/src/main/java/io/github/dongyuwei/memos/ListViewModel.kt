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
import java.time.Instant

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

    // 一次操作内一个实例，切换后粘住备用地址（分页同步不每页重付超时）；统一从 Settings.api() 拿。
    private fun api(settings: Settings) = settings.api()

    private fun emit(store: MemoStore, error: String? = null) =
        _state.update { it.copy(rows = store.list(), busy = false, error = error) }

    /** 推本地草稿：local_ → POST 创建并换服务器 id；服务器 id → PATCH。 */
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

    /** 手动同步：推草稿，然后刷新缓存。首次（或配置保存后）全量 + 删除对账；之后增量，只拉更新过的。 */
    fun syncAll(store: MemoStore, settings: Settings) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            try {
                withContext(Dispatchers.IO) {
                    val api = api(settings)
                    pushDrafts(store, api)
                    val threshold = store.getMeta(META_SYNC_THRESHOLD)?.toLongOrNull()
                    val all = mutableListOf<Memo>()
                    var token: String? = null
                    do {
                        // 1000 = 服务端 MaxPageSize（多要会被钳制）：2233 条 12 请求 → 3，
                        // 高 RTT 网络下省的是往返次数。增量通常只有一页。
                        // 全量 filter=null（评论也是 memo 也要缓存，prune 要看见每一行）；
                        // 增量 updated_ts > 阈值（评论也有 updated_ts，一并拉到）。
                        val filter = if (threshold == null) null else incrementalFilter(threshold)
                        val resp = api.list(pageSize = 1000, pageToken = token, filter = filter)
                        all += resp.memos
                        token = resp.nextPageToken.ifEmpty { null }
                    } while (token != null)
                    // One transaction for the whole batch: ~7x faster writes than per-row
                    // autocommit (bench: 2233 rows, 1.9s → 0.27s). Fetch stays outside the
                    // transaction; prune runs as its own tiny transaction afterwards.
                    store.upsertAll(all)
                    if (threshold == null) {
                        // Full list pulled: prune rows deleted on the server since last sync.
                        store.pruneSyncedMissing(all.map { it.id })
                    }
                    // 增量证明不了删除（删除不留足迹，缺席只有对着全集才有意义），只有全量路径 prune。
                    // 阈值只在拉取成功后写：失败下次同步重付同一窗口，不丢更新。
                    store.setMeta(META_SYNC_THRESHOLD, nextThreshold(threshold, all).toString())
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
                    when {
                        // 代理在线、后端失联（mac mini 断电时 VPS 回 502）：是"连不上"而不是"拒绝内容"，
                        // 走 IOException 那条路落草稿。信任边界不变：4xx 与其余 5xx 仍如实报错、不落草稿。
                        e.isGatewayError -> {
                            if (existing == null) store.insertDraft(content)
                            else store.saveOfflineDraft(existing.id, content)
                            SaveResult.DraftSaved
                        }
                        // Ghost：备忘在服务器上已被删（web 删的，增量不同步删除）。
                        // 如实报错并指出去处；不落草稿（服务端拒绝不是网络问题，见上面的信任边界）。
                        e.httpCode == 404 ->
                            SaveResult.Failed("这条备忘已在服务器上删除，可在列表长按删除本地副本")
                        else -> SaveResult.Failed(e.message ?: "保存失败")
                    }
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
                    } catch (e: ApiException) {
                        if (e.httpCode == 404) {
                            // Ghost：服务器上已经没了（web 删的，增量同步对不了账，缓存里会残留）。
                            // 本地副本一并删掉，用户看到的就是“删除成功”。
                            // 26.11.3 实测：DELETE 不存在的 memo 返回 404 + "memo not found"。
                            store.deleteLocal(local.id)
                            SaveResult.Deleted
                        } else if (e.isGatewayError) {
                            // 代理回的 502/503/504：后端失联，和连不上是一回事。
                            SaveResult.Failed("删除需要联网")
                        } else {
                            SaveResult.Failed(e.message ?: "删除失败")
                        }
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

    companion object {
        const val META_SYNC_THRESHOLD = "sync_threshold"

        /** 增量重叠窗（秒）：覆盖分页竞态（几秒）与同秒并列更新；重拉无害（upsert 幂等）。 */
        const val SYNC_OVERLAP_SEC = 60L

        /**
         * 下一次增量阈值 = max(当前阈值, 本批最大 updateTime − 重叠窗)，epoch 秒。
         * updateTime 来自服务端，阈值因此就在服务端时钟域——没有手机与服务器的钟差问题；
         * 重叠窗补分页竞态：翻页途中被更新的 memo 可能错过它那一页，它的 updateTime 落在
         * 最近几秒内，下一轮会被重新拉到。
         */
        fun nextThreshold(current: Long?, memos: List<Memo>): Long {
            val maxUpdate = memos.mapNotNull { runCatching { Instant.parse(it.updateTime).epochSecond }.getOrNull() }.maxOrNull()
            if (maxUpdate == null) return current ?: 0L
            val candidate = maxUpdate - SYNC_OVERLAP_SEC
            return if (current == null) candidate else maxOf(current, candidate)
        }

        /** memos 过滤：阈值之后更新过的。timestamp(epoch) + 比较运算符在 26.11.3 实测可用；list() 会照常 URL 编码。 */
        fun incrementalFilter(thresholdEpochSec: Long) = "updated_ts > timestamp($thresholdEpochSec)"
    }
}
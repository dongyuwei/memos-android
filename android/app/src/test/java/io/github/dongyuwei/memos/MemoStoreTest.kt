package io.github.dongyuwei.memos

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MemoStoreTest {
    private lateinit var store: MemoStore

    @Before
    fun setup() {
        store = MemoStore(ApplicationProvider.getApplicationContext())
    }

    private fun memo(id: String, content: String, update: String = "", create: String = update) =
        Memo(name = "memos/$id", content = content, updateTime = update, createTime = create)

    @Test
    fun metaRoundTrip() {
        // 增量同步阈值存在 meta 表；配置保存时会被显式清除（下次同步全量重建基线）。
        assertNull(store.getMeta("sync_threshold"))
        store.setMeta("sync_threshold", "100")
        assertEquals("100", store.getMeta("sync_threshold"))
        store.setMeta("sync_threshold", "200") // 覆盖写
        assertEquals("200", store.getMeta("sync_threshold"))
        store.clearMeta("sync_threshold")
        assertNull(store.getMeta("sync_threshold"))
    }

    @Test
    fun ordersByUpdateTimeThenCreateTime() {
        store.upsert(memo("a", "x", "2026-01-01T00:00:00Z"))
        store.upsert(memo("b", "y", "2026-03-01T00:00:00Z"))
        store.upsert(memo("c", "z", "2026-03-01T00:00:00Z", create = "2026-02-01T00:00:00Z"))
        store.upsert(memo("d", "w", "2026-03-01T00:00:00Z", create = "2026-02-15T00:00:00Z"))
        assertEquals(listOf("b", "d", "c", "a"), store.list().map { it.id })
    }

    @Test
    fun commentsStayOutOfTheListAndComeBackInOrder() {
        store.upsert(memo("p", "parent", "2026-01-01T00:00:00Z"))
        store.upsert(memo("c2", "second", "2026-01-03T00:00:00Z").copy(parent = "memos/p"))
        store.upsert(memo("c1", "first", "2026-01-02T00:00:00Z").copy(parent = "memos/p"))
        store.upsert(memo("other", "elsewhere", "2026-01-04T00:00:00Z").copy(parent = "memos/q"))
        // 列表只看顶层备忘；评论按创建时间正序挂在自己的备忘下，别人的评论不串台。
        assertEquals(listOf("p"), store.list().map { it.id })
        assertEquals(listOf("c1", "c2"), store.commentsOf("p").map { it.id })
        assertEquals(listOf("other"), store.commentsOf("q").map { it.id })
        assertEquals(emptyList<String>(), store.commentsOf("missing").map { it.id })
    }

    @Test
    fun searchSkipsComments() {
        store.upsert(memo("p", "shared keyword", "2026-01-01T00:00:00Z"))
        store.upsert(memo("c1", "shared keyword comment", "2026-01-02T00:00:00Z").copy(parent = "memos/p"))
        assertEquals(listOf("p"), store.search(listOf("shared")).map { it.id })
    }

    @Test
    fun offlineDraftsCoverNotesAndComments() {
        val note = store.insertDraft("离线备忘")
        val comment = store.insertDraft("离线评论", parent = "memos/p")
        // 评论不进列表，但必须在 drafts() 里，否则「同步」永远传不上去。
        assertEquals(listOf(note, comment), store.drafts().map { it.id })
        assertEquals("memos/p", store.get(comment)?.memo?.parent)
        assertEquals(listOf(comment), store.commentsOf("p").map { it.id })
        assertEquals(listOf(note), store.list().map { it.id }) // 备忘草稿仍要在列表里显示
    }

    @Test
    fun draftsSortFirst() {
        store.upsert(memo("a", "x", "2026-01-01T00:00:00Z"))
        val draftId = store.insertDraft("local note")
        assertEquals(listOf(draftId, "a"), store.list().map { it.id })
        assertTrue(store.list().first().isDraft)
    }

    @Test
    fun searchRequiresAllKeywordsAndMatchesCaseInsensitively() {
        store.upsert(memo("a", "Hello World foo"))
        store.upsert(memo("b", "hello bar"))
        assertEquals(listOf("a"), store.search(listOf("hello", "foo")).map { it.id })
        assertEquals(emptyList<String>(), store.search(listOf("hello", "missing")).map { it.id })
        assertEquals(listOf("a"), store.search(listOf("HELLO", "Foo")).map { it.id })
    }

    @Test
    fun searchEscapesLikeWildcards() {
        store.upsert(memo("a", "100% sure"))
        store.upsert(memo("b", "100x sure"))
        // "%" must match literally, not as SQL wildcard.
        assertEquals(listOf("a"), store.search(listOf("100%")).map { it.id })
        assertEquals(listOf("a"), store.search(listOf("%")).map { it.id })
        assertEquals(emptyList<String>(), store.search(listOf("100x_")).map { it.id })
    }

    @Test
    fun offlineDraftMarksPendingAndKeepsServerId() {
        store.upsert(memo("srv1", "original", "2026-01-01T00:00:00Z"))
        store.saveOfflineDraft("srv1", "edited offline")
        val local = store.get("srv1")!!
        assertEquals("edited offline", local.memo.content)
        assertTrue(local.isDraft)
        assertEquals(listOf("srv1"), store.drafts().map { it.id })
    }

    @Test
    fun offlineEditBumpsDraftToTopByLocalMtime() {
        // 老 memo（updateTime 很早）离线编辑后必须浮到草稿区最上面：
        // 它的服务端 update_time 还是老值，草稿区内排序依据只能是本地修改时刻。
        store.upsert(memo("old", "old", "2025-06-01T00:00:00Z"))
        val draft = store.insertDraft("newer draft")
        Thread.sleep(5) // local_mtime 毫秒粒度，确保两次修改不同毫秒
        store.saveOfflineDraft("old", "edited offline")
        assertEquals(listOf("old", draft), store.list().map { it.id })
        // 上传顺序依旧按创建先后（drafts() 的语义不变）：old 的 create_time 更早，先传
        assertEquals(listOf("old", draft), store.drafts().map { it.id })
    }

    @Test
    fun insertDraftStampsLocalTimesForTheCard() {
        val id = store.insertDraft("x")
        val local = store.get(id)!!
        assertTrue(local.memo.createTime.isNotEmpty()) // 卡片时间不显示空白
        assertTrue(local.localMtime > 0) // 草稿区排序 + 卡片本地时刻
    }

    @Test
    fun attachmentsRoundTrip() {
        val atts = listOf(
            Attachment(name = "attachments/abc123", filename = "截图 1.png", type = "image/png"),
            Attachment(name = "attachments/def456", filename = "photo.jpg", type = "image/jpeg"),
        )
        store.upsert(memo("a", "x").copy(attachments = atts))
        assertEquals(atts, store.get("a")!!.memo.attachments)
        // 无附件的老行解析为空列表而不是崩溃
        store.upsert(memo("b", "y"))
        assertEquals(emptyList<Attachment>(), store.get("b")!!.memo.attachments)
    }

    @Test
    fun upsertAllWritesEveryRowAsSynced() {
        store.upsertAll(listOf(memo("a", "x", "2026-01-01T00:00:00Z"), memo("b", "y", "2026-02-01T00:00:00Z")))
        assertEquals(listOf("b", "a"), store.list().map { it.id }) // update_time DESC
        assertTrue(store.list().all { it.state == STATE_SYNCED })
    }

    @Test
    fun adoptAfterCreateReplacesLocalRow() {
        val localId = store.insertDraft("note")
        store.adoptAfterCreate(localId, memo("srv9", "note", "2026-01-02T00:00:00Z"))
        assertNull(store.get(localId))
        val adopted = store.get("srv9")!!
        assertEquals(STATE_SYNCED, adopted.state)
        assertEquals(emptyList<String>(), store.drafts().map { it.id })
    }

    @Test
    fun pruneSyncedMissingRemovesServerDeletedRowsAndKeepsDrafts() {
        store.upsert(memo("a", "x"))
        store.upsert(memo("b", "y"))
        val localId = store.insertDraft("local note")
        store.saveOfflineDraft("b", "edited offline")
        store.pruneSyncedMissing(listOf("b"))
        assertNull(store.get("a")) // deleted on the server
        assertEquals("edited offline", store.get("b")!!.memo.content) // unsent edit stays
        assertNotNull(store.get(localId)) // local-only draft stays
    }

    @Test
    fun pruneSyncedMissingWithEmptyListClearsSyncedRowsOnly() {
        store.upsert(memo("a", "x"))
        val localId = store.insertDraft("local note")
        store.pruneSyncedMissing(emptyList())
        assertNull(store.get("a"))
        assertNotNull(store.get(localId))
    }
}
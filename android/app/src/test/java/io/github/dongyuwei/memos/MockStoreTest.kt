package io.github.dongyuwei.memos

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant

/**
 * 进程内假服务器（[MockStore]）当 HttpSender 驱动真实 [MemosApi]：请求不过网，
 * 断言过滤 / 分页 / 404 的端到端语义。真服务器失联期间的读写测试走这里。
 */
class MockStoreTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun storeFile() = File(tmp.root, "mock.json")
    private fun api(store: MockStore = MockStore(storeFile())) = MemosApi("http://mock.local", "mock", store)

    @Test
    fun crudRoundTrip() {
        val api = api()
        val m = api.create("hello 演示")
        assertTrue(m.id.startsWith("mock_"))
        assertEquals("hello 演示", api.get(m.id).content)
        val u = api.update(m.id, "hello 改")
        assertEquals("hello 改", u.content)
        assertTrue(Instant.parse(u.updateTime) >= Instant.parse(m.updateTime))
        api.delete(m.id)
        val e = assertThrows(ApiException::class.java) { api.get(m.id) }
        assertEquals(404, e.httpCode)
        // ghost 路径：删不存在也回 404
        assertEquals(404, assertThrows(ApiException::class.java) { api.delete("mock_不存在") }.httpCode)
    }

    @Test
    fun listFiltersCommentsAndPaginates() {
        val api = api()
        val a = api.create("one"); val b = api.create("two"); val c = api.create("three")
        val c1 = api.create("c1", parent = "memos/${a.id}")
        // 默认 filter（parent == null）把评论挡在列表外；种子 4 条 + 新建 3 条 = 7
        val top = api.list(pageSize = 50).memos
        assertEquals(7, top.size)
        assertTrue(top.none { it.isComment })
        assertEquals(listOf(c1.id), api.comments(a.id).map { it.id }) // 评论：创建正序
        assertEquals(1, api.get(a.id).commentCount) // 父备忘徽标跟着涨
        // filter=null 全量（评论也在内）：种子 6 + 新建 4 = 10，两页走完
        val all = buildList {
            var token: String? = null
            do {
                val r = api.list(pageSize = 2, pageToken = token, filter = null)
                addAll(r.memos.map { it.id })
                token = r.nextPageToken.ifEmpty { null }
            } while (token != null)
        }
        assertEquals(10, all.size)
        assertTrue(all.containsAll(listOf(a.id, b.id, c.id)))
    }

    @Test
    fun incrementalFilterOnlyReturnsNewer() {
        val api = api()
        val a = api.create("older")
        Thread.sleep(1100) // updateTime 秒级粒度，保证两批隔秒
        val b = api.create("newer")
        val threshold = Instant.parse(a.updateTime).epochSecond
        val fresh = api.list(pageSize = 100, filter = ListViewModel.incrementalFilter(threshold)).memos
        assertEquals(listOf(b.id), fresh.map { it.id }) // 种子都在阈值前，只有 b 过线
    }

    @Test
    fun statePersistsAcrossInstances() {
        api().create("persist")
        // 新实例从盘上读回，不是同一个对象——真的验证了持久化
        val fresh = api(MockStore(storeFile()))
        assertEquals(1, fresh.list(pageSize = 50, filter = null).memos.count { it.content == "persist" })
    }

    @Test
    fun attachmentRoundTrip() {
        val store = MockStore(storeFile())
        val api = api(store)
        val m = api.create("with image")
        val att = api.createAttachment("pic.png", "image/png", byteArrayOf(1, 2, 3))
        api.setMemoAttachments(m.id, listOf(att))
        assertEquals(listOf(att), api.get(m.id).attachments)
        val bytes = store.readFileBytes(att.id)
        assertTrue(bytes != null && bytes.size == 3)
        api.deleteAttachment(att.id)
        assertEquals(emptyList<Attachment>(), api.get(m.id).attachments)
    }
}

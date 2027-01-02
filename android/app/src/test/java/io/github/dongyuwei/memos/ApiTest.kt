package io.github.dongyuwei.memos

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import java.io.IOException
import java.time.Instant
import org.junit.Test

class ApiTest {
    private var lastReq: HttpRequest? = null
    private var respond = HttpResponse(200, "{\"memos\":[]}")
    private fun api() = MemosApi("http://host:5230/", "memos_pat_test") { req ->
        lastReq = req
        respond
    }

    @Test
    fun listUsesApiRouteAndBearerAuth() = runBlocking {
        respond = HttpResponse(200, """{"memos":[{"name":"memos/abc","content":"hi","updateTime":"2026-01-02T03:04:05Z","visibility":"PRIVATE","futureField":1}]}""")
        val memos = api().list().memos
        val req = lastReq!!
        assertEquals("GET", req.method)
        // trailing slash trimmed; URLEncoder form-encodes the filter (spaces as
        // "+"), which the gateway decodes back to "parent == null" -- verified
        // against a live 26.11.3: the expression drops comments from the list.
        assertEquals("http://host:5230/api/memos?page_size=200&filter=parent+%3D%3D+null", req.url)
        assertEquals("Bearer memos_pat_test", req.headers["Authorization"])
        assertEquals("abc", memos[0].id)
        assertEquals("hi", memos[0].content)
    }

    @Test
    fun createSendsFlatBody() = runBlocking {
        respond = HttpResponse(200, """{"name":"memos/abc","content":"x"}""")
        api().create("# hello")
        val req = lastReq!!
        assertEquals("POST", req.method)
        assertEquals("http://host:5230/api/memos", req.url)
        assertEquals("application/json", req.headers["Content-Type"])
        // 0.29.1 silently drops content nested under "memo": the body must be flat.
        assertEquals("""{"content":"# hello","visibility":"PRIVATE"}""", req.body)
    }

    @Test
    fun updateSendsFlatBodyWithoutMask() = runBlocking {
        respond = HttpResponse(200, """{"name":"memos/abc"}""")
        api().update("abc", "new")
        val req = lastReq!!
        assertEquals("PATCH", req.method)
        assertEquals("http://host:5230/api/memos/abc", req.url)
        // The gateway infers the update mask from the body.
        assertNull(req.headers["X-Update-Mask"])
        assertEquals("""{"content":"new","visibility":"PRIVATE"}""", req.body)
    }

    @Test
    fun commentIsAMemoWithParent() = runBlocking {
        respond = HttpResponse(200, """{"name":"memos/c1","content":"hi","parent":"memos/abc"}""")
        val c = api().create("hi", parent = "memos/abc")
        assertEquals("c1", c.id)
        assertEquals("POST", req().method)
        assertEquals("http://host:5230/api/memos", req().url)
        assertEquals("""{"content":"hi","visibility":"PRIVATE","parent":"memos/abc"}""", req().body)
    }

    @Test
    fun commentListingFiltersByParent() = runBlocking {
        respond = HttpResponse(200, """{"memos":[{"name":"memos/c1","parent":"memos/abc"}]}""")
        assertEquals(listOf("c1"), api().comments("abc").map { it.id })
        // URLEncoder form-encodes the expression; the gateway decodes it back.
        assertEquals(
            "http://host:5230/api/memos?page_size=200&filter=parent+%3D%3D+%22memos%2Fabc%22",
            req().url,
        )
    }

    @Test
    fun deleteHitsMemoRoute() = runBlocking {
        respond = HttpResponse(200, "{}")
        api().delete("abc")
        assertEquals("DELETE", req().method)
        assertEquals("http://host:5230/api/memos/abc", req().url)
        assertNull(req().body)
    }

    private fun req() = lastReq!!

    @Test
    fun attachmentEndpointsShape() = runBlocking {
        respond = HttpResponse(200, """{"name":"attachments/att1","filename":"a.png","type":"image/png"}""")
        val att = api().createAttachment("a.png", "image/png", byteArrayOf(1, 2, 3))
        assertEquals("att1", att.id)
        assertEquals("POST", req().method)
        assertEquals("http://host:5230/api/attachments", req().url)
        // bytes 走 proto-JSON 的 base64：[1,2,3] -> "AQID"
        assertEquals("""{"filename":"a.png","type":"image/png","content":"AQID"}""", req().body)
        respond = HttpResponse(200, "{}")
        api().setMemoAttachments("abc", listOf(Attachment(name = "attachments/att1")))
        assertEquals("PATCH", req().method)
        assertEquals("http://host:5230/api/memos/abc/attachments", req().url)
        assertEquals("""{"attachments":[{"name":"attachments/att1"}]}""", req().body)
        api().deleteAttachment("att1")
        assertEquals("DELETE", req().method)
        assertEquals("http://host:5230/api/attachments/att1", req().url)
    }

    @Test
    fun errorBodyMessageSurfaces() {
        respond = HttpResponse(404, """{"code":5,"message":"memo not found","details":[]}""")
        val e = assertThrows(ApiException::class.java) { api().get("abc") }
        assertEquals(404, e.httpCode)
        assertEquals("memo not found", e.message)
    }

    @Test
    fun nonJsonErrorStillReportsHttpCode() {
        respond = HttpResponse(502, "<html>bad gateway</html>")
        val e = assertThrows(ApiException::class.java) { api().list() }
        assertEquals(502, e.httpCode)
        assertEquals("HTTP 502", e.message)
    }

    @Test
    fun normalizeServerRejectsGarbage() {
        assertNull(normalizeServer("example.com"))
        assertNull(normalizeServer("ftp://x"))
        assertNull(normalizeServer("https://"))
        assertNull(normalizeServer("https://host/path"))
        assertEquals("https://host:5230", normalizeServer(" https://host:5230/ "))
        assertEquals("http://100.101.190.83:5230", normalizeServer("http://100.101.190.83:5230"))
    }

    @Test
    fun incrementalThresholdUsesServerClockWithOverlap() {
        val max = "2026-12-27T03:34:50Z"
        val memos = listOf(
            Memo(name = "memos/a", updateTime = max),
            Memo(name = "memos/b", updateTime = "2026-12-26T00:00:00Z"),
        )
        val expected = Instant.parse(max).epochSecond - ListViewModel.SYNC_OVERLAP_SEC
        // 首次（无阈值）：最大 updateTime − 重叠窗。
        assertEquals(expected, ListViewModel.nextThreshold(null, memos))
        // 单调：更旧的批次不把阈值拉回去。
        assertEquals(expected, ListViewModel.nextThreshold(expected, listOf(Memo(name = "memos/c", updateTime = "2026-12-01T00:00:00Z"))))
        // 更新的批次推进它。
        val newer = "2026-12-28T00:00:00Z"
        assertEquals(
            Instant.parse(newer).epochSecond - ListViewModel.SYNC_OVERLAP_SEC,
            ListViewModel.nextThreshold(expected, listOf(Memo(name = "memos/d", updateTime = newer))),
        )
        // 空批次 / 坏 updateTime：保持当前阈值；空 + 无阈值 → 0（等价于拉全集）。
        assertEquals(expected, ListViewModel.nextThreshold(expected, emptyList()))
        assertEquals(expected, ListViewModel.nextThreshold(expected, listOf(Memo(name = "memos/e", updateTime = ""))))
        assertEquals(0L, ListViewModel.nextThreshold(null, emptyList()))
    }

    @Test
    fun incrementalFilterShape() {
        // 26.11.3 实测可用：timestamp(epoch) + 比较运算符；list() 会照常 URL 编码这个 filter。
        assertEquals("updated_ts > timestamp(1735290000)", ListViewModel.incrementalFilter(1735290000))
    }

    @Test
    fun failoverOnIoExceptionAndSticksToFallback() {
        val calls = mutableListOf<String>()
        val api = MemosApi(listOf("http://primary:5230/", "http://fallback:5230"), "memos_pat_test") { req ->
            calls += req.url
            if (req.url.startsWith("http://primary")) throw IOException("connect timed out")
            HttpResponse(200, "{\"memos\":[]}")
        }
        api.list(pageSize = 1)
        assertEquals(2, calls.size)
        assertTrue(calls[0].startsWith("http://primary:5230/api/memos"))
        assertTrue(calls[1].startsWith("http://fallback:5230/api/memos"))
        // 粘住备用地址：第二个请求不再给主地址付连接超时。
        api.list(pageSize = 1)
        assertEquals(3, calls.size)
        assertTrue(calls[2].startsWith("http://fallback:5230/api/memos"))
    }

    @Test
    fun singleServerFailsWithoutRetry() {
        // 只配一台（或未配备用）：退化为 failover 之前的行为——试一次、不重试、不切换，
        // 抛的是真实的 IOException 而不是兑底的 "no server configured"。
        var calls = 0
        val api = MemosApi(listOf("http://only:5230"), "memos_pat_test") {
            calls++
            throw IOException("connect timed out")
        }
        val e = assertThrows(IOException::class.java) { api.list(pageSize = 1) }
        assertEquals("connect timed out", e.message)
        assertEquals(1, calls)
    }

    @Test
    fun httpErrorDoesNotFailover() {
        val calls = mutableListOf<String>()
        val api = MemosApi(listOf("http://primary:5230", "http://fallback:5230"), "memos_pat_test") { req ->
            calls += req.url
            HttpResponse(401, """{"message":"bad token"}""")
        }
        val e = assertThrows(ApiException::class.java) { api.list(pageSize = 1) }
        assertEquals(401, e.httpCode)
        assertEquals(1, calls.size) // 服务器已应答，不试备用地址
    }

    @Test
    fun gatewayErrorsCountAsUnreachableButOtherCodesDoNot() {
        // mac mini 断电时公网 VPS 替后端回 502（HTML 正文，没有 message 字段）：
        // 这是"后端不可达"，调用方据此落草稿；401/404/500 等仍是服务器的明确答复，不落草稿。
        val api = MemosApi("http://host:5230", "memos_pat_test") { HttpResponse(502, "<html>502 Bad Gateway</html>") }
        val e = assertThrows(ApiException::class.java) { api.create("x") }
        assertEquals(502, e.httpCode)
        assertEquals("HTTP 502", e.message)
        assertTrue(e.isGatewayError)
        assertTrue(ApiException(503, "").isGatewayError)
        assertTrue(ApiException(504, "").isGatewayError)
        for (code in listOf(400, 401, 404, 500, 501)) assertFalse(ApiException(code, "").isGatewayError)
    }

    @Test
    fun failoverThrowsLastIoExceptionWhenBothDown() {
        val api = MemosApi(listOf("http://primary:5230", "http://fallback:5230"), "memos_pat_test") { req ->
            throw IOException(if (req.url.contains("primary")) "primary down" else "fallback down")
        }
        val e = assertThrows(IOException::class.java) { api.list(pageSize = 1) }
        assertEquals("fallback down", e.message)
    }

    @Test
    fun settingsFallbackRoundTrip() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val s = Settings.forDir(dir)
            s.save("https://primary:5230/", "memos_pat_x", "http://fallback:5230/")
            assertEquals("https://primary:5230", s.server)
            assertEquals("http://fallback:5230", s.serverFallback)
            assertEquals(listOf("https://primary:5230", "http://fallback:5230"), s.servers)
            s.save("https://primary:5230", "memos_pat_x") // 不传备用即清掉
            assertNull(s.serverFallback)
            assertEquals(listOf("https://primary:5230"), s.servers)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun settingsRoundTrip() {
        val dir = kotlin.io.path.createTempDirectory().toFile()
        try {
            val s = Settings.forDir(dir)
            assertNull(s.server)
            assertNull(s.token)
            s.save("https://host:5230/", "memos_pat_x")
            assertEquals("https://host:5230", s.server) // trailing slash trimmed
            assertEquals("memos_pat_x", s.token)
            s.clear()
            assertNull(s.server)
        } finally {
            dir.deleteRecursively()
        }
    }
}
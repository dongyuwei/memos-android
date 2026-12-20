package io.github.dongyuwei.memos

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Test

class ApiTest {
    private var lastReq: HttpRequest? = null
    private var respond = HttpResponse(200, "{\"memos\":[]}")
    private fun api() = MemosApi("http://host:5230/", "memos_pat_test") { req ->
        lastReq = req
        respond
    }

    @Test
    fun listUsesV1RouteAndBearerAuth() = runBlocking {
        respond = HttpResponse(200, """{"memos":[{"name":"memos/abc","content":"hi","updateTime":"2026-01-02T03:04:05Z","visibility":"PRIVATE","futureField":1}]}""")
        val memos = api().list().memos
        val req = lastReq!!
        assertEquals("GET", req.method)
        assertEquals("http://host:5230/api/v1/memos?page_size=200", req.url) // trailing slash trimmed
        assertEquals("Bearer memos_pat_test", req.headers["Authorization"])
        assertNull(req.headers["X-Update-Mask"])
        assertEquals("abc", memos[0].id)
        assertEquals("hi", memos[0].content)
    }

    @Test
    fun createSendsFlatBody() = runBlocking {
        respond = HttpResponse(200, """{"name":"memos/abc","content":"x"}""")
        api().create("# hello")
        val req = lastReq!!
        assertEquals("POST", req.method)
        assertEquals("http://host:5230/api/v1/memos", req.url)
        assertEquals("application/json", req.headers["Content-Type"])
        // 0.29.1 silently drops content nested under "memo": the body must be flat.
        assertEquals("""{"content":"# hello","visibility":"PRIVATE"}""", req.body)
    }

    @Test
    fun updateSendsMaskHeaderAndFlatBody() = runBlocking {
        respond = HttpResponse(200, """{"name":"memos/abc"}""")
        api().update("abc", "new")
        val req = lastReq!!
        assertEquals("PATCH", req.method)
        assertEquals("http://host:5230/api/v1/memos/abc", req.url)
        assertEquals("content", req.headers["X-Update-Mask"])
        assertEquals("""{"content":"new","visibility":"PRIVATE"}""", req.body)
    }

    @Test
    fun deleteHitsMemoRoute() = runBlocking {
        respond = HttpResponse(200, "{}")
        api().delete("abc")
        assertEquals("DELETE", req().method)
        assertEquals("http://host:5230/api/v1/memos/abc", req().url)
        assertNull(req().body)
    }

    private fun req() = lastReq!!

    @Test
    fun attachmentEndpointsShape() = runBlocking {
        respond = HttpResponse(200, """{"name":"attachments/att1","filename":"a.png","type":"image/png"}""")
        val att = api().createAttachment("a.png", "image/png", byteArrayOf(1, 2, 3))
        assertEquals("att1", att.id)
        assertEquals("POST", req().method)
        assertEquals("http://host:5230/api/v1/attachments", req().url)
        // bytes 走 proto-JSON 的 base64：[1,2,3] -> "AQID"
        assertEquals("""{"filename":"a.png","type":"image/png","content":"AQID"}""", req().body)
        respond = HttpResponse(200, "{}")
        api().setMemoAttachments("abc", listOf(Attachment(name = "attachments/att1")))
        assertEquals("PATCH", req().method)
        assertEquals("http://host:5230/api/v1/memos/abc/attachments", req().url)
        assertEquals("""{"attachments":[{"name":"attachments/att1"}]}""", req().body)
        api().deleteAttachment("att1")
        assertEquals("DELETE", req().method)
        assertEquals("http://host:5230/api/v1/attachments/att1", req().url)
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
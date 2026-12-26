package io.github.dongyuwei.memos

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.Properties

class ApiException(val httpCode: Int, message: String) : Exception(message)

/** 一条备忘一次取回的评论上限；取满这个数就说明列表可能被截断。 */
const val COMMENT_PAGE = 200

/**
 * Seam so unit tests can assert the request shape without a socket; the JVM's
 * HttpURLConnection rejects PATCH while Android's (OkHttp-backed) does not.
 */
data class HttpRequest(val method: String, val url: String, val headers: Map<String, String>, val body: String?)

data class HttpResponse(val code: Int, val body: String)

fun interface HttpSender {
    fun send(req: HttpRequest): HttpResponse
}

/** Production sender. Never log req.headers: they contain the PAT. */
object JdkHttpSender : HttpSender {
    override fun send(req: HttpRequest): HttpResponse {
        val conn = (URL(req.url).openConnection() as HttpURLConnection).apply {
            requestMethod = req.method
            connectTimeout = 10_000
            readTimeout = 15_000
            req.headers.forEach { (k, v) -> setRequestProperty(k, v) }
            if (req.body != null) doOutput = true
        }
        try {
            if (req.body != null) conn.outputStream.use { it.write(req.body.toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            return HttpResponse(code, stream?.use { it.readBytes().decodeToString() } ?: "")
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * memos 26.11.3 REST API. Flat JSON bodies (content nested under "memo" is
 * silently dropped), Bearer PAT auth, /api prefix. The old /api/v1 prefix
 * returns 410 Gone since 26.10.0.
 */
class MemosApi(
    private val server: String,
    private val token: String,
    private val sender: HttpSender = JdkHttpSender,
) {
    // explicitDefaults: visibility must always be sent; omitting it is fine
    // server-side but keeps the request identical to the curl-verified shape.
    // explicitNulls=false keeps a null parent (a top-level memo) out of the body.
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }

    // Default filter keeps comments out of the list: since 26.10 a comment is a
    // memo with a parent, and ListMemos returns them mixed in. ListMemoComments
    // is gone; comments come from the same endpoint with a parent filter.
    fun list(
        pageSize: Int = 200,
        pageToken: String? = null,
        filter: String? = "parent == null",
    ): ListMemosResponse {
        val path = StringBuilder("/api/memos?page_size=$pageSize")
        if (filter != null) path.append("&filter=").append(java.net.URLEncoder.encode(filter, "UTF-8"))
        if (!pageToken.isNullOrEmpty()) path.append("&page_token=").append(java.net.URLEncoder.encode(pageToken, "UTF-8"))
        return json.decodeFromString(request("GET", path.toString()))
    }

    /** Comments on one memo, oldest first. */
    fun comments(memoId: String, pageSize: Int = COMMENT_PAGE): List<Memo> =
        list(pageSize = pageSize, filter = """parent == "memos/$memoId"""").memos

    fun get(id: String): Memo =
        json.decodeFromString(request("GET", "/api/memos/$id"))

    /** parent != null posts a comment on that memo (immutable once set). */
    fun create(content: String, parent: String? = null): Memo {
        val body = json.encodeToString(CreateBody(content, parent = parent))
        return json.decodeFromString(request("POST", "/api/memos", body))
    }

    // No update mask: the gateway infers it from the body (X-Update-Mask was
    // never read, not even by 0.29.1).
    fun update(id: String, content: String): Memo {
        val body = json.encodeToString(CreateBody(content))
        return json.decodeFromString(request("PATCH", "/api/memos/$id", body))
    }

    fun delete(id: String) {
        request("DELETE", "/api/memos/$id")
    }

    /** 上传附件（base64 JSON，同 web 的 uploadService）。 */
    fun createAttachment(filename: String, mime: String, bytes: ByteArray): Attachment {
        val body = json.encodeToString(CreateAttachmentBody(filename, mime, Base64.getEncoder().encodeToString(bytes)))
        return json.decodeFromString(request("POST", "/api/attachments", body))
    }

    /** 整体覆盖备忘的附件列表（web 的 SetMemoAttachments）；增删排序都走它。 */
    fun setMemoAttachments(memoId: String, attachments: List<Attachment>) {
        request(
            "PATCH", "/api/memos/$memoId/attachments",
            json.encodeToString(SetAttachmentsBody(attachments.map { AttachmentRef(it.name) })),
        )
    }

    fun deleteAttachment(id: String) {
        request("DELETE", "/api/attachments/$id")
    }

    // kotlinx needs a type for CreateBody; a tiny dedicated class avoids
    // leaking unrelated fields into the request body.
    @Serializable
    private data class CreateBody(val content: String, val visibility: String = "PRIVATE", val parent: String? = null)

    @Serializable
    private data class CreateAttachmentBody(val filename: String, val type: String, val content: String)

    @Serializable
    private data class SetAttachmentsBody(val attachments: List<AttachmentRef>)

    @Serializable
    private data class AttachmentRef(val name: String)

    private fun request(method: String, path: String, body: String? = null): String {
        val headers = buildMap {
            put("Authorization", "Bearer $token")
            if (body != null) put("Content-Type", "application/json")
        }
        val resp = sender.send(HttpRequest(method, server.trimEnd('/') + path, headers, body))
        if (resp.code !in 200..299) throw ApiException(resp.code, errorMessage(resp.code, resp.body))
        return resp.body
    }

    private fun errorMessage(code: Int, text: String): String {
        val message = try {
            Json.parseToJsonElement(text).jsonObject["message"]?.jsonPrimitive?.content
        } catch (_: Exception) {
            null
        }
        return message ?: "HTTP $code"
    }
}

/** Server URL + PAT in the app-private files dir. Sandbox protects it; no backup. */
class Settings private constructor(private val file: File) {
    val server: String? get() = props().getProperty("server")?.takeIf { it.isNotEmpty() }
    val token: String? get() = props().getProperty("token")?.takeIf { it.isNotEmpty() }

    fun save(server: String, token: String) {
        val p = Properties().apply {
            setProperty("server", server.trim().trimEnd('/'))
            setProperty("token", token.trim())
        }
        file.writer().use { p.store(it, null) }
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
    }

    fun clear() = file.delete()

    private fun props(): Properties {
        val p = Properties()
        if (file.exists()) file.inputStream().use { p.load(it) }
        return p
    }

    companion object {
        fun forDir(dir: File) = Settings(File(dir, "config.properties"))
    }
}

/** Validates and normalizes a user-entered server URL. */
fun normalizeServer(raw: String): String? {
    val s = raw.trim().trimEnd('/')
    if (!s.startsWith("https://") && !s.startsWith("http://")) return null
    val rest = s.substringAfter("://")
    if (rest.isEmpty() || rest.contains('/') || rest.contains(' ')) return null
    return s
}
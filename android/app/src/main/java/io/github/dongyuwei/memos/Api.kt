package io.github.dongyuwei.memos

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.Properties

class ApiException(val httpCode: Int, message: String) : Exception(message) {
    /**
     * 网关类错误（502/503/504）：反向代理或 tailscale serve 在线，但后端 memos 本体连不上
     * （家里的 mac mini 断电时，公网 VPS 就这样替它回 502）。这不是服务器拒绝内容，
     * 而是"服务器不可达"——调用方与 IOException 同等对待（落草稿、下次同步再传）。
     * 其余 4xx/5xx 仍是服务器的明确答复，照旧如实报错。
     */
    val isGatewayError: Boolean get() = httpCode == 502 || httpCode == 503 || httpCode == 504
}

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

// 超时取值来自实测（2026-12-27，2242 条备忘的库，mac-mini 后端）：
// tailscale 路径连接 25ms、全量同步 0.6s；VPS 路径手机侧 TCP+TLS ~1s、TTFB 1.1–1.7s、
// 1.5MB 整页 2.7–9.2s。tailscale 关闭时对端 IP 的 TCP 不会快速失败，而是一路挂到超时
// （小米 10 Pro 真机验证），所以 connectTimeout 就是主服务器挂掉时每次操作要多等的时长：
// 取 5s，比正常连接的最坏值大一个数量级（误切无害，备用是同一后端），又不至于让用户干等。
// readTimeout 是"两次收到字节之间"的上限而非整页下载时长，15s 覆盖移动网丢包重传的停顿。
const val SERVER_CONNECT_TIMEOUT_MS = 5_000
const val SERVER_READ_TIMEOUT_MS = 15_000

/** Production sender. Never log req.headers: they contain the PAT. */
object JdkHttpSender : HttpSender {
    override fun send(req: HttpRequest): HttpResponse {
        val conn = (URL(req.url).openConnection() as HttpURLConnection).apply {
            requestMethod = req.method
            connectTimeout = SERVER_CONNECT_TIMEOUT_MS
            readTimeout = SERVER_READ_TIMEOUT_MS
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
    private val servers: List<String>,
    private val token: String,
    private val sender: HttpSender = JdkHttpSender,
) {
    /** 单服务器调用的兼容入口。 */
    constructor(server: String, token: String, sender: HttpSender = JdkHttpSender) :
        this(listOf(server), token, sender)

    init { require(servers.isNotEmpty()) { "at least one server is required" } }

    // Currently believed-reachable server. Starts at the primary; an IOException
    // (connect/read timeout, refused, unknown host) advances it and it *sticks*
    // for the rest of this instance's life, so a multi-page sync doesn't pay the
    // connect timeout on every page. A fresh MemosApi re-probes the primary, so
    // recovery is automatic on the next operation.
    // 实例按"一次操作"创建、在单个后台线程里顺序用完即弃（见 ListViewModel 与各 Screen），
    // 不跨线程共享，activeIndex 因此无需加锁；将来若要共享实例，先加同步。
    private var activeIndex = 0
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
        var lastIo: IOException? = null
        while (activeIndex < servers.size) {
            try {
                val resp = sender.send(HttpRequest(method, servers[activeIndex].trimEnd('/') + path, headers, body))
                if (resp.code !in 200..299) throw ApiException(resp.code, errorMessage(resp.code, resp.body))
                return resp.body
            } catch (e: ApiException) {
                // Server is reachable and answered; the same backend + PAT behind
                // the fallback would answer the same. Don't fail over on 4xx/5xx.
                throw e
            } catch (e: IOException) {
                lastIo = e
                activeIndex++ // 切到下一台并粘住：后续请求直接走它，不再等主服务器超时
            }
        }
        throw lastIo ?: IOException("no server configured")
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
    /** 备用服务器地址（可选）；旧配置没有此键，返回 null，主地址照常可用。 */
    val serverFallback: String? get() = props().getProperty("serverFallback")?.takeIf { it.isNotEmpty() }
    /** 主地址优先、备用其次，去重后的请求地址列表。 */
    val servers: List<String> get() = listOfNotNull(server, serverFallback).distinct()
    val token: String? get() = props().getProperty("token")?.takeIf { it.isNotEmpty() }

    /** 语音输入的识别语言："zh"（默认）或 "en"（VoiceModels.LANG_*）。 */
    val voiceLang: String get() = props().getProperty("voiceLang")?.takeIf { it.isNotEmpty() } ?: "zh"

    /** REST 调用点（VM、编辑页图片、评论区）统一从这里拿实例：一次操作一个实例，用完即弃。 */
    fun api(): MemosApi = MemosApi(servers, token!!)

    fun save(server: String, token: String, fallbackServer: String? = null) {
        val p = Properties().apply {
            setProperty("server", server.trim().trimEnd('/'))
            setProperty("token", token.trim())
            val fb = fallbackServer?.trim()?.trimEnd('/').orEmpty()
            if (fb.isEmpty()) remove("serverFallback") else setProperty("serverFallback", fb)
        }
        write(p)
    }

    fun saveVoiceLang(lang: String) {
        val p = props()
        p.setProperty("voiceLang", lang)
        write(p)
    }

    fun clear() = file.delete()

    private fun write(p: Properties) {
        file.writer().use { p.store(it, null) }
        file.setReadable(false, false)
        file.setReadable(true, true)
        file.setWritable(false, false)
        file.setWritable(true, true)
    }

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
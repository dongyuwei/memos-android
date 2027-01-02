package io.github.dongyuwei.memos

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.time.Instant
import java.util.Base64

/**
 * 测试替身：进程内的 memos 假服务器，当 [HttpSender] 塞进 [MemosApi]——真服务器不可达时
 * 读写测试走它，请求不过网，MemosApi 的过滤 / 分页 / 404 语义原样跑。
 *
 * 2027-01-02 曾以“演示模式”（设置页开关）进过 App，真机验证完成后按用户要求从产品里拿掉，
 * 只留作单测的 fake。实现的只是 App 用到的子集：memo CRUD、`parent == null` /
 * `parent == "memos/<id>"` / 增量 `updated_ts > timestamp(N)` 三种 filter、page_token（offset）
 * 分页、附件上传（base64）/列表覆盖/删除、404 `memo not found`。id 形如 mock_<n>，不是
 * local_ 前缀。状态每次变更全量重写到 JSON 文件，新建实例即从盘上读回。
 */
class MockStore(private val file: File) : HttpSender {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    private var state: MockState = if (file.exists()) load() else seed().also { persist(it) }

    override fun send(req: HttpRequest): HttpResponse = handle(req)

    private fun load(): MockState =
        runCatching { json.decodeFromString<MockState>(file.readText()) }.getOrElse { seed() }

    // 首次（或文件损坏）：一小把示例备忘，含一条带评论的。
    private fun seed(): MockState {
        fun at(secondsAgo: Long) = Instant.now().minusSeconds(secondsAgo).toString()
        fun memo(id: String, content: String, secondsAgo: Long, parent: String = "", cc: Int = 0) = Memo(
            name = "memos/$id", content = content, visibility = "PRIVATE",
            createTime = at(secondsAgo), updateTime = at(secondsAgo), parent = parent, commentCount = cc,
        )
        val comments = listOf(
            memo("mock_5", "灵岩山好呀，山顶能看到太湖。", 170000, parent = "memos/mock_3"),
            memo("mock_6", "天气预报说周六有雨，备选：博物馆。", 160000, parent = "memos/mock_3"),
        )
        return MockState(
            memos = listOf(
                memo("mock_1", "欢迎来到 memos", 3600),
                memo("mock_2", "购物清单\n\n- 咖啡豆\n- 挂耳", 86400),
                memo("mock_3", "徒步计划：周六早上灵岩山，带 2L 水。", 172800, cc = 2),
                memo("mock_4", "看完了《置身事内》。", 259200),
            ) + comments,
            nextMemo = 7, // 计数器跳过种子 id，别撞号
        )
    }

    private fun persist(s: MockState) {
        file.parentFile?.mkdirs()
        val tmp = File(file.absolutePath + ".tmp")
        tmp.writeText(json.encodeToString(MockState.serializer(), s))
        if (!tmp.renameTo(file)) { // 同目录 rename 失败极为罕见，兜底直写
            file.writeText(tmp.readText())
            tmp.delete()
        }
    }

    private fun countComments(id: String) = state.memos.count { it.parent == "memos/$id" }

    private fun filterMemos(filter: String?): List<Memo> {
        val f = filter?.trim().orEmpty()
        val all = state.memos
        return when {
            f.isEmpty() -> all
            f.startsWith("parent ==") -> {
                val rhs = f.removePrefix("parent ==").trim()
                if (rhs == "null") all.filter { it.parent.isEmpty() }
                else all.filter { it.parent == rhs.trim('"') }.sortedBy { it.createTime } // 评论：创建正序
            }
            f.contains("updated_ts >") -> {
                val threshold = Regex("timestamp\\((\\d+)\\)").find(f)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                all.filter { m -> runCatching { Instant.parse(m.updateTime).epochSecond }.getOrDefault(0L) > threshold }
            }
            else -> all // 认不出的 filter 不装死：全量返回（假服务器，宁可多给）
        }
    }

    private fun respondList(memos: List<Memo>, pageSize: Int, pageToken: String?): String {
        val offset = pageToken?.toIntOrNull() ?: 0
        val page = memos.drop(offset).take(pageSize)
        val next = if (offset + pageSize < memos.size) (offset + pageSize).toString() else ""
        return json.encodeToString(ListMemosResponse.serializer(), ListMemosResponse(page, next))
    }

    @Synchronized
    fun handle(req: HttpRequest): HttpResponse {
        val uri = URI(req.url)
        val path = uri.path.orEmpty()
        val q = uri.rawQuery.orEmpty()
        fun param(name: String): String? {
            for (pair in q.split('&')) {
                val kv = pair.split('=', limit = 2)
                if (kv.size == 2 && URLDecoder.decode(kv[0], "UTF-8") == name) return URLDecoder.decode(kv[1], "UTF-8")
            }
            return null
        }
        val jsonBody: JsonObject? = runCatching { Json.parseToJsonElement(req.body.orEmpty()).jsonObject }.getOrNull()
        fun str(key: String): String = jsonBody?.get(key)?.let { (it as? JsonPrimitive)?.contentOrNull } ?: ""
        fun memoJson(m: Memo) = json.encodeToString(Memo.serializer(), m)

        return when {
            path == "/api/memos" && req.method == "GET" ->
                ok(respondList(filterMemos(param("filter")), param("page_size")?.toIntOrNull() ?: 200, param("page_token")))

            path == "/api/memos" && req.method == "POST" -> {
                val id = "mock_${state.nextMemo}"
                val now = Instant.now().toString()
                val parent = str("parent")
                val memo = Memo(
                    name = "memos/$id", content = str("content"),
                    visibility = str("visibility").ifBlank { "PRIVATE" },
                    createTime = now, updateTime = now, parent = parent,
                )
                state = state.copy(memos = state.memos + memo, nextMemo = state.nextMemo + 1)
                if (parent.isNotEmpty()) { // 评论：父备忘的徽标数跟着涨
                    val pid = parent.substringAfterLast('/')
                    state = state.copy(memos = state.memos.map { if (it.id == pid) it.copy(commentCount = countComments(pid)) else it })
                }
                persist(state)
                ok(memoJson(memo))
            }

            // 附件列表覆盖要排在通用 PATCH content 之前：startsWith 会先吃掉这个形状
            path.matches(Regex("/api/memos/[^/]+/attachments")) && req.method == "PATCH" -> {
                val id = path.split('/')[3]
                val m = state.memos.firstOrNull { it.id == id } ?: return notFound()
                val names = (jsonBody?.get("attachments") as? JsonArray)?.mapNotNull { e ->
                    (e as? JsonObject)?.get("name")?.let { (it as? JsonPrimitive)?.contentOrNull }
                }.orEmpty()
                val atts = names.mapNotNull { n -> state.attachments.firstOrNull { it.name == n } }
                val updated = m.copy(attachments = atts, updateTime = Instant.now().toString())
                state = state.copy(memos = state.memos.map { if (it.id == id) updated else it })
                persist(state)
                ok("{}")
            }

            path.startsWith("/api/memos/") && req.method == "GET" ->
                state.memos.firstOrNull { it.id == path.removePrefix("/api/memos/") }?.let { ok(memoJson(it)) } ?: notFound()

            path.startsWith("/api/memos/") && req.method == "PATCH" -> {
                val id = path.removePrefix("/api/memos/")
                val m = state.memos.firstOrNull { it.id == id } ?: return notFound()
                val updated = m.copy(content = str("content"), updateTime = Instant.now().toString())
                state = state.copy(memos = state.memos.map { if (it.id == id) updated else it })
                persist(state)
                ok(memoJson(updated))
            }

            path.startsWith("/api/memos/") && req.method == "DELETE" -> {
                val id = path.removePrefix("/api/memos/")
                if (state.memos.none { it.id == id }) return notFound()
                // 连带删掉它的评论（演示里更自洽；App 的 ghost 路径用不到“评论留存”这条语义）
                val gone = state.memos.filter { it.id == id || it.parent == "memos/$id" }.map { it.id }.toSet()
                state = state.copy(memos = state.memos.filterNot { it.id in gone })
                persist(state)
                ok("{}")
            }

            path == "/api/attachments" && req.method == "POST" -> {
                val id = "mock_a${state.nextAtt}"
                val att = Attachment(
                    name = "attachments/$id",
                    filename = str("filename").ifBlank { "image" },
                    type = str("type").ifBlank { "image/jpeg" },
                )
                state = state.copy(
                    attachments = state.attachments + att,
                    blobs = state.blobs + (id to str("content")),
                    nextAtt = state.nextAtt + 1,
                )
                persist(state)
                ok(json.encodeToString(Attachment.serializer(), att))
            }

            path.startsWith("/api/attachments/") && req.method == "DELETE" -> {
                val id = path.removePrefix("/api/attachments/")
                if (state.attachments.none { it.id == id }) return notFound()
                state = state.copy(
                    attachments = state.attachments.filterNot { it.id == id },
                    blobs = state.blobs - id,
                    memos = state.memos.map { m -> m.copy(attachments = m.attachments.filterNot { it.id == id }) },
                )
                persist(state)
                ok("{}")
            }

            else -> HttpResponse(404, """{"message":"not found"}""")
        }
    }

    /** 上传过的附件字节（base64 解回），附件测试用。 */
    @Synchronized
    fun readFileBytes(attId: String): ByteArray? =
        state.blobs[attId]?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }

    private fun ok(body: String) = HttpResponse(200, body)
    private fun notFound() = HttpResponse(404, """{"message":"memo not found"}""")
}

@Serializable
private data class MockState(
    val memos: List<Memo> = emptyList(),
    val attachments: List<Attachment> = emptyList(),
    val blobs: Map<String, String> = emptyMap(), // attachment id -> base64 内容
    val nextMemo: Long = 1,
    val nextAtt: Long = 1,
)

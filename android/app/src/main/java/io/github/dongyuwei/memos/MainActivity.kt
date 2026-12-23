package io.github.dongyuwei.memos

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings.forDir(filesDir)
        val store = MemoStore(applicationContext)
        val shared = sharedContent(intent)
        setContent {
            MaterialTheme {
                var screen by remember {
                    mutableStateOf(
                        when {
                            settings.server == null || settings.token == null -> Screen.Setup
                            shared != null -> Screen.Memo(null, shared) // 分享进来：新备忘编辑页预填
                            else -> Screen.List
                        }
                    )
                }
                val snackbar = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
                    Column(Modifier.padding(padding).fillMaxSize()) {
                        when (val s = screen) {
                            Screen.Setup -> SetupScreen(
                                settings = settings,
                                onBack = { screen = Screen.List },
                                onConnected = { screen = Screen.List },
                            )
                            Screen.List -> MemoListScreen(
                                store = store,
                                settings = settings,
                                onError = { scope.launch { snackbar.showSnackbar(it) } },
                                onOpen = { local -> screen = Screen.Memo(local) },
                                onNew = { screen = Screen.Memo(null) },
                                onOpenSettings = { screen = Screen.Setup },
                            )
                            is Screen.Memo -> MemoEditScreen(
                                store = store,
                                settings = settings,
                                existing = s.local,
                                share = s.share,
                                onDone = { screen = Screen.List },
                                onError = { scope.launch { snackbar.showSnackbar(it) } },
                            )
                        }
                    }
                }
            }
        }
    }
}

private sealed interface Screen {
    data object Setup : Screen
    data object List : Screen
    data class Memo(val local: LocalMemo?, val share: ShareContent? = null) : Screen
}

/** 别的 app 分享进来的内容（ACTION_SEND）：文字 + 图片，合到同一条备忘。 */
data class ShareContent(val text: String, val uris: List<Uri>)

/** EXTRA_TEXT 文字 + EXTRA_STREAM 图片（单图或 ArrayList 多图；多图常走 Serializable 通道存，所以用 getParcelableArrayListExtra 取）。 */
@Suppress("DEPRECATION")
internal fun sharedContent(intent: Intent): ShareContent? {
    if (intent.action != Intent.ACTION_SEND) return null
    val text = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty()
    val uris = intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)
        ?: listOfNotNull(intent.getParcelableExtra<Parcelable>(Intent.EXTRA_STREAM) as? Uri)
    return if (text.isEmpty() && uris.isEmpty()) null else ShareContent(text, uris)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SetupScreen(settings: Settings, onBack: () -> Unit, onConnected: () -> Unit) {
    var server by remember { mutableStateOf(settings.server ?: "") }
    var token by remember { mutableStateOf(settings.token ?: "") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("连接 memos 服务器", style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            value = server, onValueChange = { server = it },
            label = { Text("服务器地址，如 https://host:5230") },
            modifier = Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
        )
        if (server.startsWith("http://")) {
            Text(
                "⚠ 明文 http：内容和 Access Token 不加密。仅在 Tailscale 等加密链路下使用，推荐 tailscale serve 转 https。",
                color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
            )
        }
        OutlinedTextField(
            value = token, onValueChange = { token = it },
            label = { Text("Access Token (memos_pat_...)") },
            visualTransformation = PasswordVisualTransformation(),
            modifier = Modifier.fillMaxWidth(), singleLine = true,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !busy,
                onClick = {
                    val s = normalizeServer(server)
                    if (s == null) { error = "地址必须以 http:// 或 https:// 开头"; return@Button }
                    if (token.isBlank()) { error = "请输入 Access Token"; return@Button }
                    error = null
                    busy = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { MemosApi(s, token.trim()).list(pageSize = 1) }
                            settings.save(s, token.trim())
                            onConnected()
                        } catch (e: Exception) {
                            error = "连接失败：${e.message}"
                        }
                        busy = false
                    }
                },
            ) { Text(if (busy) "连接中…" else "连接") }
            // 已有配置时才给返回（首次进入没有可回的列表）；不点“连接”直接返回则配置不变。
            if (settings.server != null) {
                TextButton(onClick = onBack) { Text("返回主界面") }
            }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MemoListScreen(
    store: MemoStore,
    settings: Settings,
    onError: (String) -> Unit,
    onOpen: (LocalMemo) -> Unit,
    onNew: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    val vm: ListViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    var searchRows by remember { mutableStateOf<List<LocalMemo>?>(null) }
    var confirmDelete by remember { mutableStateOf<LocalMemo?>(null) }

    LaunchedEffect(Unit) { vm.boot(store, settings) }

    // Keyword search over the local cache; empty query falls back to the list.
    LaunchedEffect(query, state.rows) {
        val kws = query.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        searchRows = if (kws.isEmpty()) null
        else withContext(Dispatchers.IO) { store.search(kws) }
    }

    val rows = searchRows ?: state.rows

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("memos · ${settings.server?.substringAfter("://") ?: ""}") },
                actions = {
                    TextButton(enabled = !state.busy, onClick = { vm.syncAll(store, settings) }) {
                        Text(if (state.busy) "同步中…" else "同步")
                    }
                    TextButton(onClick = onOpenSettings) { Text("设置") }
                },
            )
        },
        floatingActionButton = { FloatingActionButton(onClick = onNew) { Text("+") } },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                label = { Text("搜索（空格分词，全部包含）") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
            )
            state.error?.let {
                Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            }
            if (rows.isEmpty()) {
                Text(
                    if (query.isNotBlank()) "没有匹配 ${query.trim().split(Regex("\\s+")).size} 个关键词的备忘"
                    else "暂无备忘，点 + 新建",
                    Modifier.padding(16.dp),
                )
            }
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(8.dp)) {
                items(rows, key = { it.id }) { local ->
                    Card(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
                            .clickable { onOpen(local) },
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                local.memo.content.lineSequence().firstOrNull()?.take(120)?.ifBlank { "（空）" } ?: "（空）",
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Row {
                                Text(
                                    local.memo.updateTime.take(16).replace('T', ' ') +
                                        if (local.memo.visibility == "PRIVATE") " · 私密" else "",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                if (local.isDraft) {
                                    Text(
                                        " · 草稿未上传",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.tertiary,
                                    )
                                }
                            }
                            TextButton(onClick = { confirmDelete = local }) {
                                Text("删除", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }

    confirmDelete?.let { local ->
        AlertDialog(
            onDismissRequest = { confirmDelete = null },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = null
                    vm.delete(store, settings, local) { r -> if (r is SaveResult.Failed) onError(r.message) }
                }) { Text("删除") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } },
            text = { Text(if (local.isDraft) "删除这条本地草稿？" else "删除这条备忘？服务器上的也会删除。") },
        )
    }
}

@Composable
private fun MemoEditScreen(
    store: MemoStore,
    settings: Settings,
    existing: LocalMemo?,
    share: ShareContent?,
    onDone: () -> Unit,
    onError: (String) -> Unit,
) {
    val context = LocalContext.current
    var draft by remember { mutableStateOf(existing?.memo?.content ?: share?.text.orEmpty()) }
    var editing by remember { mutableStateOf(existing == null) } // existing memos open rendered
    // 编辑态的图片列表（仿 memos web：缩略图 + 删除 + 上下移动），保存时整体写回。
    var attachments by remember { mutableStateOf(existing?.memo?.attachments.orEmpty()) }
    // 分享进来的图片直接当待上传项，和选择器选的同走保存流程。
    var items by remember {
        mutableStateOf(attachments.map { ImgItem.Existing(it) } + share?.uris.orEmpty().map { pendingItem(context, it) })
    }
    var uploading by remember { mutableStateOf(false) }
    val vm: ListViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val server = settings.server.orEmpty()
    val token = settings.token.orEmpty()
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        items = items + uris.map { pendingItem(context, it) }
    }

    // 按钮行放在内容 Column 的首个子元素（sticky）：本机键盘弹出时 Scaffold 的
    // topBar 会被 IME 压成 0 高度（实测 title/actions bounds 全 0），不可靠。
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (existing == null) "新备忘" else "备忘",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
            )
            if (editing) {
                TextButton(enabled = !state.busy && !uploading, onClick = { pickImages.launch(arrayOf("image/*")) }) { Text("图片") }
                if (existing != null) {
                    TextButton(onClick = {
                        draft = existing.memo.content
                        items = attachments.map { ImgItem.Existing(it) }
                        editing = false
                    }) { Text("取消") }
                } else {
                    TextButton(onClick = onDone) { Text("取消") }
                }
                TextButton(
                    enabled = !state.busy && !uploading,
                    onClick = {
                        vm.save(store, settings, existing, draft) { r ->
                            when (r) {
                                is SaveResult.Saved -> {
                                    val removed = existing?.memo?.attachments
                                        ?.filterNot { a -> items.any { (it as? ImgItem.Existing)?.att?.name == a.name } }
                                        .orEmpty()
                                    if (items.isEmpty() && removed.isEmpty()) {
                                        if (existing != null) editing = false else onDone()
                                    } else {
                                        uploading = true
                                        scope.launch {
                                            try {
                                                val fresh = withContext(Dispatchers.IO) {
                                                    val api = MemosApi(server, token)
                                                    persistImages(api, r.memo.id, items, removed) { uri ->
                                                        context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: ByteArray(0)
                                                    }
                                                    api.get(r.memo.id).also { store.upsert(it) }
                                                }
                                                // 查看模式立即用新附件列表，不用回列表刷新才看得见
                                                attachments = fresh.attachments
                                                if (existing != null) editing = false else onDone()
                                            } catch (e: Exception) {
                                                onError("图片保存失败：${e.message}")
                                            }
                                            uploading = false
                                        }
                                    }
                                }
                                is SaveResult.DraftSaved -> {
                                    val n = items.count { it is ImgItem.Pending }
                                    onError(
                                        if (n > 0) "服务器连不上，已存为本地草稿；$n 张图片需联网后重新插入"
                                        else "服务器连不上，已存为本地草稿，联网后点“同步”上传",
                                    )
                                    onDone()
                                }
                                is SaveResult.Failed -> onError(r.message)
                                SaveResult.Deleted -> Unit // 编辑页不会收到
                            }
                        }
                    },
                ) { Text(if (state.busy || uploading) "保存中…" else "保存") }
            } else {
                TextButton(onClick = { editing = true }) { Text("编辑") }
                TextButton(onClick = onDone) { Text("返回") }
            }
        }
        if (editing) {
            OutlinedTextField(
                value = draft, onValueChange = { draft = it },
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 8.dp),
                label = { Text("Markdown 原文") },
            )
            // 图片列表在正文下面（同 memos web）。
            if (items.isNotEmpty()) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                    items.forEachIndexed { i, item ->
                        ImgRow(
                            item = item, index = i, count = items.size,
                            server = server, token = token,
                            onUp = {
                                val l = items.toMutableList()
                                val t = l[i - 1]; l[i - 1] = l[i]; l[i] = t
                                items = l
                            },
                            onDown = {
                                if (i < items.size - 1) {
                                    val l = items.toMutableList()
                                    val t = l[i + 1]; l[i + 1] = l[i]; l[i] = t
                                    items = l
                                }
                            },
                            onRemove = { items = items.toMutableList().also { it.removeAt(i) } },
                        )
                    }
                }
            }
        } else {
            // 正文 + 附件图片：v0.29 的图片在 attachments 字段里，不在正文 markdown 中。
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                RenderedMarkdown(draft, Modifier.fillMaxWidth())
                attachments
                    .filter { it.type.startsWith("image/") }
                    .forEach { att ->
                        AttachmentImage(server, token, att, Modifier.padding(horizontal = 8.dp, vertical = 4.dp), onSaved = onError)
                    }
            }
        }
    }
}

/** 编辑态的一行附件：缩略图 + 文件名 + 上移/下移/删除。 */
@Composable
private fun ImgRow(
    item: ImgItem, index: Int, count: Int,
    server: String, token: String,
    onUp: () -> Unit, onDown: () -> Unit, onRemove: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        when (item) {
            is ImgItem.Existing -> ThumbImage(server, token, item.att)
            is ImgItem.Pending -> UriThumbImage(item.uri)
        }
        Text(
            when (item) {
                is ImgItem.Existing -> item.att.filename
                is ImgItem.Pending -> item.name
            },
            style = MaterialTheme.typography.bodySmall, maxLines = 1,
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
        )
        TextButton(enabled = index > 0, onClick = onUp) { Text("↑") }
        TextButton(enabled = index < count - 1, onClick = onDown) { Text("↓") }
        TextButton(onClick = onRemove) { Text("✕", color = MaterialTheme.colorScheme.error) }
    }
}

/**
 * Markwon 渲染进 TextView（滚动由外层 Compose Column 负责）；链接可点。
 * 备忘的习惯是单回车即换行，而 markdown 把单个换行当空格——行尾补两个空格变成硬换行。
 */
@Composable
private fun RenderedMarkdown(markdown: String, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val markwon = remember {
        io.noties.markwon.Markwon.builder(context)
            .usePlugin(io.noties.markwon.ext.tables.TablePlugin.create(context))
            .build()
    }
    androidx.compose.ui.viewinterop.AndroidView(
        modifier = modifier,
        factory = {
            android.widget.TextView(context).apply {
                textSize = 16f
                setPadding(48, 32, 48, 32)
                // 默认 TextView 不可选中（长按无选区），仅编辑态的 TextField 能选。
                setTextIsSelectable(true)
                movementMethod = android.text.method.LinkMovementMethod.getInstance()
            }
        },
        update = { tv ->
            (tv as android.widget.TextView).let { view ->
                markwon.setMarkdown(view, markdown.replace("\n", "  \n"))
            }
        },
    )
}
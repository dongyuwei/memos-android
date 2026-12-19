package io.github.dongyuwei.memos

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import androidx.compose.foundation.text.KeyboardOptions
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
        setContent {
            MaterialTheme {
                var screen by remember {
                    mutableStateOf(if (settings.server != null && settings.token != null) Screen.List else Screen.Setup)
                }
                val snackbar = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
                    Column(Modifier.padding(padding).fillMaxSize()) {
                        when (val s = screen) {
                            Screen.Setup -> SetupScreen(settings) { screen = Screen.List }
                            Screen.List -> MemoListScreen(
                                store = store,
                                settings = settings,
                                onError = { scope.launch { snackbar.showSnackbar(it) } },
                                onOpen = { local -> screen = Screen.Memo(local) },
                                onNew = { screen = Screen.Memo(null) },
                                onResetConfig = {
                                    settings.clear()
                                    screen = Screen.Setup
                                },
                            )
                            is Screen.Memo -> MemoEditScreen(
                                store = store,
                                settings = settings,
                                existing = s.local,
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
    data class Memo(val local: LocalMemo?) : Screen
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SetupScreen(settings: Settings, onConnected: () -> Unit) {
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
    onResetConfig: () -> Unit,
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
                    TextButton(enabled = !state.busy, onClick = { vm.refresh(store, settings) }) { Text("刷新") }
                    TextButton(enabled = !state.busy, onClick = { vm.syncAll(store, settings) }) {
                        Text(if (state.busy) "同步中…" else "同步")
                    }
                    TextButton(onClick = onResetConfig) { Text("设置") }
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MemoEditScreen(
    store: MemoStore,
    settings: Settings,
    existing: LocalMemo?,
    onDone: () -> Unit,
    onError: (String) -> Unit,
) {
    var draft by remember { mutableStateOf(existing?.memo?.content ?: "") }
    var editing by remember { mutableStateOf(existing == null) } // existing memos open rendered
    val vm: ListViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (existing == null) "新备忘" else "备忘") },
                actions = {
                    if (editing) {
                        if (existing != null) {
                            TextButton(onClick = { draft = existing.memo.content; editing = false }) { Text("取消") }
                        } else {
                            TextButton(onClick = onDone) { Text("取消") }
                        }
                        TextButton(
                            enabled = !state.busy,
                            onClick = {
                                vm.save(store, settings, existing, draft) { r ->
                                    when (r) {
                                        SaveResult.Saved -> if (existing != null) {
                                            editing = false
                                        } else onDone()
                                        is SaveResult.DraftSaved -> {
                                            onError("服务器连不上，已存为本地草稿，联网后点“同步”上传")
                                            onDone()
                                        }
                                        is SaveResult.Failed -> onError(r.message)
                                    }
                                }
                            },
                        ) { Text(if (state.busy) "保存中…" else "保存") }
                    } else {
                        TextButton(onClick = { editing = true }) { Text("编辑") }
                        TextButton(onClick = onDone) { Text("返回") }
                    }
                },
            )
        },
    ) { padding ->
        if (editing) {
            OutlinedTextField(
                value = draft, onValueChange = { draft = it },
                modifier = Modifier.padding(padding).fillMaxSize().padding(8.dp),
                label = { Text("Markdown 原文") },
            )
        } else {
            RenderedMarkdown(draft, Modifier.padding(padding).fillMaxSize())
        }
    }
}

/** Markwon renders into a TextView inside a ScrollView; links stay tappable. */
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
            val tv = android.widget.TextView(context).apply {
                textSize = 16f
                setPadding(48, 32, 48, 32)
                movementMethod = android.text.method.LinkMovementMethod.getInstance()
            }
            android.widget.ScrollView(context).apply {
                addView(tv)
                isFillViewport = true
            }
        },
        update = {
            (it as android.widget.ScrollView).getChildAt(0)
                .let { tv -> (tv as android.widget.TextView).apply { markwon.setMarkdown(this, markdown) } }
        },
    )
}
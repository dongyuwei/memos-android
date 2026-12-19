package io.github.dongyuwei.memos

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings.forDir(filesDir)
        setContent {
            MaterialTheme {
                val context = LocalContext.current
                var screen by remember {
                    mutableStateOf(if (settings.server != null && settings.token != null) Screen.List else Screen.Setup)
                }
                var reloads by remember { mutableStateOf(0) }
                val snackbar = remember { SnackbarHostState() }
                val scope = rememberCoroutineScope()
                Scaffold(snackbarHost = { SnackbarHost(snackbar) }) { padding ->
                    Column(Modifier.padding(padding).fillMaxSize()) {
                        when (val s = screen) {
                            Screen.Setup -> SetupScreen(settings) {
                                screen = Screen.List
                                reloads++
                            }
                            Screen.List -> androidx.compose.runtime.key(reloads) { MemoListScreen(
                                settings = settings,
                                onError = { scope.launch { snackbar.showSnackbar(it) } },
                                onOpen = { id -> screen = Screen.Memo(id) },
                                onNew = { screen = Screen.Memo(null) },
                                onResetConfig = {
                                    settings.clear()
                                    screen = Screen.Setup
                                },
                            ) }
                            is Screen.Memo -> MemoEditScreen(
                                settings = settings,
                                memoId = s.id,
                                onDone = { screen = Screen.List; reloads++ },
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
    data class Memo(val id: String?) : Screen
}

@OptIn(ExperimentalMaterial3Api::class)
@androidx.compose.runtime.Composable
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
                "⚠ 明文 http：内容和你输入 PAT 都不加密。仅在 Tailscale 等加密链路下使用，推荐 tailscale serve 转 https。",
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
                        val memos = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            MemosApi(s, token.trim()).list(pageSize = 1)
                        }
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
@androidx.compose.runtime.Composable
private fun MemoListScreen(
    settings: Settings,
    onError: (String) -> Unit,
    onOpen: (String) -> Unit,
    onNew: () -> Unit,
    onResetConfig: () -> Unit,
) {
    val vm: ListViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    var confirmDelete by remember { mutableStateOf<Memo?>(null) }
    val scope = rememberCoroutineScope()

    fun doDelete(memo: Memo) {
        scope.launch {
            try {
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    MemosApi(settings.server!!, settings.token!!).delete(memo.id)
                }
            } catch (e: Exception) {
                onError("删除失败：${e.message}")
            }
            vm.load(settings, onError)
        }
    }

    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        vm.load(settings, onError)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("memos · ${settings.server?.substringAfter("://") ?: ""}") },
                actions = {
                    TextButton(onClick = { vm.load(settings, onError) }) { Text("刷新") }
                    TextButton(onClick = onResetConfig) { Text("设置") }
                },
            )
        },
        floatingActionButton = { FloatingActionButton(onClick = onNew) { Text("+") } },
    ) { padding ->
        when {
            state.loading && state.memos.isEmpty() ->
                Text("加载中…", Modifier.padding(padding).padding(16.dp))
            state.error != null && state.memos.isEmpty() ->
                Text(state.error!!, Modifier.padding(padding).padding(16.dp), color = MaterialTheme.colorScheme.error)
            else -> LazyColumn(Modifier.padding(padding).fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(8.dp)) {
                items(state.memos, key = { it.id }) { memo ->
                    Card(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
                            .clickable { onOpen(memo.id) },
                    ) {
                        Column(Modifier.padding(12.dp)) {
                            Text(
                                memo.content.lineSequence().firstOrNull()?.take(120)?.ifBlank { "（空）" } ?: "（空）",
                                style = MaterialTheme.typography.bodyLarge, fontFamily = FontFamily.Monospace,
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                memo.updateTime.take(16).replace('T', ' ') + if (memo.visibility == "PRIVATE") " · 私密" else "",
                                style = MaterialTheme.typography.bodySmall,
                            )
                            TextButton(onClick = { confirmDelete = memo }) {
                                Text("删除", color = MaterialTheme.colorScheme.error)
                            }
                        }
                    }
                }
            }
        }
    }

    confirmDelete?.let { memo ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirmDelete = null },
            confirmButton = { TextButton(onClick = { confirmDelete = null; doDelete(memo) }) { Text("删除") } },
            dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } },
            text = { Text("删除这条备忘？") },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@androidx.compose.runtime.Composable
private fun MemoEditScreen(
    settings: Settings,
    memoId: String?,
    onDone: () -> Unit,
    onError: (String) -> Unit,
) {
    var original by remember { mutableStateOf<String?>(null) } // loaded from server
    var draft by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf(memoId == null) } // new memo starts in edit mode
    var busy by remember { mutableStateOf(true) }
    val scope = rememberCoroutineScope()

    androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
        if (original == null && memoId != null) {
            busy = true
            scope.launch {
                try {
                    val c = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        MemosApi(settings.server!!, settings.token!!).get(memoId).content
                    }
                    original = c
                    draft = c
                } catch (e: Exception) {
                    onError("加载失败：${e.message}")
                    onDone()
                }
                busy = false
            }
        }
    }

    if (busy || original == null) {
        Text("加载中…", Modifier.padding(16.dp))
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(if (memoId != null) "备忘" else "新备忘") },
                actions = {
                    if (editing) {
                        if (memoId != null) {
                            TextButton(onClick = { draft = original!!; editing = false }) { Text("取消") }
                        }
                        TextButton(
                            enabled = !busy,
                            onClick = {
                                busy = true
                                scope.launch {
                                    try {
                                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                            val api = MemosApi(settings.server!!, settings.token!!)
                                            if (memoId != null) api.update(memoId, draft) else api.create(draft)
                                        }
                                        if (memoId != null) {
                                            original = draft
                                            editing = false
                                            busy = false
                                        } else {
                                            onDone()
                                        }
                                    } catch (e: Exception) {
                                        onError("保存失败：${e.message}")
                                        busy = false
                                    }
                                }
                            },
                        ) { Text(if (busy) "保存中…" else "保存") }
                    } else {
                        TextButton(onClick = { editing = true }) { Text("编辑") }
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
            RenderedMarkdown(original!!, Modifier.padding(padding).fillMaxSize())
        }
    }
}

/** Markwon renders into a TextView inside a ScrollView; Compose drives scrolling. */
@androidx.compose.runtime.Composable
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

package io.github.dongyuwei.memos

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Parcelable
import android.util.TypedValue
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import io.github.dongyuwei.memos.voice.DictationController
import io.github.dongyuwei.memos.voice.DictationPhase
import io.github.dongyuwei.memos.voice.DictationUiState
import io.github.dongyuwei.memos.voice.TinyAsrJni
import io.github.dongyuwei.memos.voice.VoiceModels
import io.github.dongyuwei.memos.voice.insertInto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings.forDir(filesDir)
        val store = MemoStore(applicationContext)
        val shared = sharedContent(intent)
        setContent {
            MemosTheme {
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
                // 系统栏 insets 交给各页面自己处理：设置页的渐变要顶到状态栏底下。
                Scaffold(snackbarHost = { SnackbarHost(snackbar) }) {
                    Column(Modifier.fillMaxSize()) {
                        when (val s = screen) {
                            Screen.Setup -> SetupScreen(
                                settings = settings,
                                store = store,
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
private fun SetupScreen(settings: Settings, store: MemoStore, onBack: () -> Unit, onConnected: () -> Unit) {
    var server by remember { mutableStateOf(settings.server ?: "") }
    var fallback by remember { mutableStateOf(settings.serverFallback ?: "") }
    var token by remember { mutableStateOf(settings.token ?: "") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val cs = MaterialTheme.colorScheme
    // 系统返回键 = 「返回主界面」：有可回的列表时才接管；首次启动（无服务器配置）不接管，
    // 返回键照旧退出 App——没有可回的地方。
    val canReturn = settings.server != null && settings.token != null
    BackHandler(enabled = canReturn) { onBack() }
    Box(
        Modifier.fillMaxSize()
            .background(Brush.verticalGradient(listOf(cs.primaryContainer.copy(alpha = 0.6f), cs.background, cs.background))),
        contentAlignment = Alignment.TopCenter,
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).systemBarsPadding()
                .padding(horizontal = 24.dp, vertical = 48.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 品牌标记：圆角色块 + M，不额外塞图片资源。
            Surface(color = cs.primary, shape = RoundedCornerShape(22.dp), modifier = Modifier.size(60.dp)) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        "M", style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                        color = cs.onPrimary,
                    )
                }
            }
            Spacer(Modifier.height(18.dp))
            Text("memos", style = MaterialTheme.typography.headlineMedium)
            Text(
                if (settings.server == null) "连接到你的 memos 服务器" else "修改服务器地址与 Access Token",
                style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp),
            )
            Spacer(Modifier.height(28.dp))
            Surface(color = cs.surfaceContainerLowest, shape = RoundedCornerShape(28.dp), modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    OutlinedTextField(
                        value = server, onValueChange = { server = it },
                        label = { Text("服务器地址，如 https://host:5230") },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    if (server.startsWith("http://")) {
                        Notice(
                            "⚠ 明文 http：内容和 Access Token 不加密。仅在 Tailscale 等加密链路下使用，推荐 tailscale serve 转 https。",
                            cs.errorContainer, cs.onErrorContainer,
                        )
                    }
                    OutlinedTextField(
                        value = fallback, onValueChange = { fallback = it },
                        label = { Text("备用服务器地址（可选），主地址超时后自动切换") },
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(), singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    if (fallback.startsWith("http://")) {
                        Notice(
                            "⚠ 备用地址为明文 http：内容和 Access Token 不加密。仅在加密链路下使用，推荐 https。",
                            cs.errorContainer, cs.onErrorContainer,
                        )
                    }
                    OutlinedTextField(
                        value = token, onValueChange = { token = it },
                        label = { Text("Access Token (memos_pat_...)") },
                        visualTransformation = PasswordVisualTransformation(),
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier.fillMaxWidth(), singleLine = true,
                    )
                    error?.let { Notice(it, cs.errorContainer, cs.onErrorContainer) }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        Button(
                            enabled = !busy,
                            onClick = {
                                val s = normalizeServer(server)
                                if (s == null) { error = "主地址必须以 http:// 或 https:// 开头"; return@Button }
                                val f = if (fallback.isBlank()) null else normalizeServer(fallback)
                                if (fallback.isNotBlank() && f == null) { error = "备用地址必须以 http:// 或 https:// 开头"; return@Button }
                                if (f == s) { error = "备用地址与主地址相同"; return@Button }
                                if (token.isBlank()) { error = "请输入 Access Token"; return@Button }
                                error = null
                                busy = true
                                scope.launch {
                                    try {
                                        // 主地址连不上（连接超时 5s）会自动试备用地址，任一通即视为连接成功。
                                        withContext(Dispatchers.IO) { MemosApi(listOfNotNull(s, f), token.trim()).list(pageSize = 1) }
                                        settings.save(s, token.trim(), f)
                                        // 配置变了（服务器或 token）→ 旧增量阈值不再适用，
                                        // 下次同步全量重建基线（含删除对账）。
                                        store.clearMeta(ListViewModel.META_SYNC_THRESHOLD)
                                        onConnected()
                                    } catch (e: Exception) {
                                        error = "连接失败：${e.message}"
                                    }
                                    busy = false
                                }
                            },
                            modifier = Modifier.weight(1f).height(48.dp),
                        ) { Text(if (busy) "连接中…" else "连接") }
                        // 已有配置时才给返回（首次进入没有可回的列表）；不点“连接”直接返回则配置不变。
                        if (canReturn) {
                            TextButton(onClick = onBack) { Text("返回主界面") }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
            VoiceSettingsCard(settings)
        }
    }
}

/** 语音输入卡片：识别语言（中文/English）切换 + 模型按需下载（带进度）。 */
@Composable
private fun VoiceSettingsCard(settings: Settings) {
    val cs = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var lang by remember { mutableStateOf(settings.voiceLang) }
    var downloadedTick by remember { mutableStateOf(0) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf(0f) }
    var error by remember { mutableStateOf<String?>(null) }
    val installed = remember(lang, downloadedTick) { VoiceModels.installed(context, lang) }

    Surface(color = cs.surfaceContainerLowest, shape = RoundedCornerShape(28.dp), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("语音输入", style = MaterialTheme.typography.titleMedium)
            Text(
                "离线听写（tinyasr），语音不出本机。模型约 30–36MB，首次使用需下载。",
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            )
            // 单选用复选框样式（FilterChip 的选中态在暗色下几乎看不出）：整行可点，选中行整行染 primaryContainer。
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                LangOption("中文（简体）", lang == VoiceModels.LANG_ZH) {
                    lang = VoiceModels.LANG_ZH; settings.saveVoiceLang(VoiceModels.LANG_ZH)
                }
                LangOption("English", lang == VoiceModels.LANG_EN) {
                    lang = VoiceModels.LANG_EN; settings.saveVoiceLang(VoiceModels.LANG_EN)
                }
            }
            Text(
                when {
                    downloading -> "下载中 ${ (progress * 100).toInt() }%"
                    installed -> "模型已下载（${VoiceModels.sizeMb(context, lang)}MB）"
                    else -> "模型未下载"
                },
                style = MaterialTheme.typography.bodySmall, color = cs.onSurfaceVariant,
            )
            if (downloading) {
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            } else {
                Button(
                    enabled = !downloading,
                    onClick = {
                        downloading = true
                        progress = 0f
                        error = null
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) {
                                    VoiceModels.download(context, lang) { p -> progress = p }
                                }
                                downloadedTick++
                            } catch (e: Exception) {
                                error = e.message ?: "下载失败"
                            }
                            downloading = false
                        }
                    },
                    modifier = Modifier.fillMaxWidth().height(44.dp),
                ) { Text(if (installed) "重新下载模型" else "下载模型") }
            }
            error?.let { Notice(it, cs.errorContainer, cs.onErrorContainer) }
        }
    }
}

/** 识别语言的一行：复选框 + 标签，整行可点；选中行整行染色，比 FilterChip 的选中态明显得多。 */
@Composable
private fun LangOption(label: String, selected: Boolean, onSelect: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
            .background(if (selected) cs.primaryContainer else Color.Transparent)
            .toggleable(value = selected, onValueChange = { onSelect() }, role = Role.Checkbox)
            .padding(horizontal = 10.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = selected, onCheckedChange = null) // 点击交给整行的 toggleable
        Spacer(Modifier.width(8.dp))
        Text(
            label, style = MaterialTheme.typography.bodyLarge,
            color = if (selected) cs.onPrimaryContainer else cs.onSurface,
        )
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
    val cs = MaterialTheme.colorScheme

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
                title = {
                    Column {
                        Text("memos", style = MaterialTheme.typography.titleLarge)
                        Text(
                            settings.servers.joinToString(" · ") { it.substringAfter("://") },
                            style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = cs.background),
                actions = {
                    TextButton(enabled = !state.busy, onClick = { vm.syncAll(store, settings) }) {
                        Text(if (state.busy) "同步中…" else "同步")
                    }
                    TextButton(onClick = onOpenSettings) { Text("设置") }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = onNew, shape = RoundedCornerShape(20.dp)) {
                Text("+", style = MaterialTheme.typography.headlineMedium)
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query, onValueChange = { query = it },
                label = { Text("搜索（空格分词，全部包含）") },
                singleLine = true,
                shape = RoundedCornerShape(percent = 50),
                trailingIcon = {
                    if (query.isNotEmpty()) {
                        TextButton(onClick = { query = "" }) {
                            Text("✕", style = MaterialTheme.typography.titleMedium, color = cs.onSurfaceVariant)
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
            )
            state.error?.let {
                Notice(it, cs.errorContainer, cs.onErrorContainer, Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
            }
            if (rows.isEmpty()) {
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 64.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        if (query.isNotBlank()) "没有匹配 ${query.trim().split(Regex("\\s+")).size} 个关键词的备忘"
                        else "还没有备忘\n点右下角 + 写第一条",
                        style = MaterialTheme.typography.bodyMedium, color = cs.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                    )
                }
            } else {
                LazyColumn(
                    Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                ) {
                    // 草稿区与已上传区之间一道带标签的分隔线：行序是草稿在前，
                    // 分界点 = 第一条非草稿的位置（有草稿在它上面才画）。
                    val firstSynced = rows.indexOfFirst { !it.isDraft }
                    itemsIndexed(rows, key = { _, local -> local.id }) { i, local ->
                        if (i == firstSynced && i > 0) SyncedDivider()
                        MemoCard(local, onOpen = { onOpen(local) }, onDelete = { confirmDelete = local })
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

/** 列表卡片：正文前三行 + 时间/标记，点开查看，长按删除。 */
@Composable
private fun MemoCard(local: LocalMemo, onOpen: () -> Unit, onDelete: () -> Unit) {
    val cs = MaterialTheme.colorScheme
    val images = local.memo.attachments.count { it.type.startsWith("image/") }
    Card(
        Modifier.fillMaxWidth().padding(vertical = 5.dp)
            .combinedClickable(onClick = onOpen, onLongClick = onDelete),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = cs.surfaceContainerLow),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp),
    ) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
            Text(
                local.memo.content.lineSequence().filter { it.isNotBlank() }.take(3).joinToString("\n")
                    .ifBlank { "（空）" },
                style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(9.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    // 草稿显示本地修改时刻（服务端时间对本地草稿不存在、对离线编辑已过时），
                    // 已同步的显示服务端 updateTime。
                    if (local.isDraft && local.localMtime > 0) formatLocalTime(local.localMtime)
                    else local.memo.updateTime.take(16).replace('T', ' '),
                    style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
                )
                if (local.memo.visibility == "PRIVATE") Tag("私密", cs.secondaryContainer, cs.onSecondaryContainer)
                if (local.isDraft) Tag("✎ 草稿", cs.tertiaryContainer, cs.onTertiaryContainer)
                if (images > 0) {
                    Text(
                        "📷 $images", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
                if (local.memo.commentCount > 0) {
                    Text(
                        "💬 ${local.memo.commentCount}", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
                        modifier = Modifier.padding(start = 8.dp),
                    )
                }
            }
        }
    }
}

/** 卡片上的药丸标记。 */
@Composable
private fun Tag(text: String, container: Color, content: Color) {
    Text(
        text, style = MaterialTheme.typography.labelSmall, color = content,
        modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(percent = 50)).background(container)
            .padding(horizontal = 8.dp, vertical = 2.dp),
    )
}

/**
 * 草稿区与已上传区的分界：一条细线 + 居中小字。列表排序保证草稿在前，
 * 这道线是给"最上面这批还没传上去"的视觉锚点。
 */
@Composable
private fun SyncedDivider() {
    val cs = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        HorizontalDivider(Modifier.weight(1f), color = cs.outlineVariant)
        Text(
            "已上传", style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 10.dp),
        )
        HorizontalDivider(Modifier.weight(1f), color = cs.outlineVariant)
    }
}

/** epoch millis → "yyyy-MM-dd HH:mm"（本机时区），卡片上草稿的本地修改时刻。 */
private fun formatLocalTime(epochMs: Long): String =
    java.time.Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneId.systemDefault())
        .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))

/** 提示条：淡色底 + 同色系文字，比一行裸红字柔和。 */
@Composable
private fun Notice(text: String, container: Color, content: Color, modifier: Modifier = Modifier) {
    Text(
        text, style = MaterialTheme.typography.bodySmall, color = content,
        modifier = modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(container)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    )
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
    var draft by remember { mutableStateOf(TextFieldValue(existing?.memo?.content ?: share?.text.orEmpty())) }
    var editing by remember { mutableStateOf(existing == null) } // existing memos open rendered
    // 编辑态的图片列表（仿 memos web：缩略图 + 删除 + 上下移动），保存时整体写回。
    var attachments by remember { mutableStateOf(existing?.memo?.attachments.orEmpty()) }
    // 分享进来的图片直接当待上传项，和选择器选的同走保存流程。
    var items by remember {
        mutableStateOf(attachments.map { ImgItem.Existing(it) } + share?.uris.orEmpty().map { pendingItem(context, it) })
    }
    var uploading by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf<LocalMemo?>(null) }
    val cs = MaterialTheme.colorScheme
    val vm: ListViewModel = viewModel()
    val state by vm.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val servers = settings.servers
    val token = settings.token.orEmpty()
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        items = items + uris.map { pendingItem(context, it) }
    }
    // 听写：控制器非空 = 会话进行中；HUD 显示实时文本，完成后在光标处插入。
    var dictation by remember { mutableStateOf<DictationController?>(null) }
    val dictState by (dictation?.state ?: MutableStateFlow(DictationUiState())).collectAsStateWithLifecycle()
    val dictating = dictState.phase != DictationPhase.IDLE
    fun startDictation() {
        if (dictating) return
        val c = DictationController(context.applicationContext, settings.voiceLang)
        dictation = c
        c.start(
            onFinal = { text ->
                if (text.isNotBlank()) draft = insertAtCursor(draft, text)
                c.dispose()
                if (dictation == c) dictation = null
            },
            onError = { msg ->
                onError(msg)
                c.dispose()
                if (dictation == c) dictation = null
            },
        )
    }
    val micPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startDictation() else onError("需要麦克风权限才能语音输入")
    }
    // 「取消」：新备忘直接丢弃退出，已有备忘退回查看态并丢掉未保存的改动。
    val cancelEdit = {
        if (existing == null) onDone()
        else {
            draft = TextFieldValue(existing.memo.content)
            items = attachments.map { ImgItem.Existing(it) }
            editing = false
        }
    }
    // 系统返回键 = App 内的返回/取消：查看态回列表，编辑态退回查看态。
    BackHandler { if (editing) cancelEdit() else onDone() }

    // 按钮行放在内容 Column 的首个子元素（sticky）：本机键盘弹出时 Scaffold 的
    // topBar 会被 IME 压成 0 高度（实测 title/actions bounds 全 0），不可靠。
    Column(Modifier.fillMaxSize().systemBarsPadding()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (existing == null) "新备忘" else "备忘",
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f).padding(start = 8.dp),
            )
            if (editing) {
                TextButton(enabled = !state.busy && !uploading && !dictating, onClick = { pickImages.launch(arrayOf("image/*")) }) { Text("图片") }
                // 听写入口：缺原生库不显示；未授权则请求权限；未下载模型提示去处。
                if (TinyAsrJni.available) {
                    TextButton(
                        enabled = !state.busy && !uploading && !dictating,
                        onClick = {
                            if (!VoiceModels.installed(context, settings.voiceLang)) {
                                onError("语音模型未下载：请到 设置 → 语音输入 下载")
                            } else {
                                micPermission.launch(android.Manifest.permission.RECORD_AUDIO)
                            }
                        },
                    ) { Text("🎤") }
                }
                TextButton(enabled = !dictating, onClick = cancelEdit) { Text("取消") }
                Button(
                    enabled = !state.busy && !uploading && !dictating,
                    onClick = {
                        vm.save(store, settings, existing, draft.text) { r ->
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
                                                    val api = settings.api()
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
                Button(onClick = { editing = true }) { Text("编辑") }
                if (existing != null) {
                    TextButton(onClick = { confirmDelete = existing }) { Text("删除", color = cs.error) }
                }
                TextButton(onClick = onDone) { Text("返回") }
            }
        }
        confirmDelete?.let { target ->
            AlertDialog(
                onDismissRequest = { confirmDelete = null },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDelete = null
                        vm.delete(store, settings, target) { r ->
                            // 删除成功（含 ghost：服务器 404 视为已删）回列表；失败留在原地报错。
                            if (r is SaveResult.Failed) onError(r.message) else onDone()
                        }
                    }) { Text("删除") }
                },
                dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } },
                text = { Text(if (target.isDraft) "删除这条本地草稿？" else "删除这条备忘？服务器上的也会删除。") },
            )
        }
        if (editing) {
            // 听写 HUD：状态 + 取消/完成一行，下面是实时转写预览区（多行，超高滚动，自动跟随最新）。
            if (dictating) {
                val hudScroll = rememberScrollState()
                LaunchedEffect(dictState.visible) { hudScroll.animateScrollTo(hudScroll.maxValue) }
                Surface(
                    color = cs.secondaryContainer,
                    shape = RoundedCornerShape(16.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Column(Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                when (dictState.phase) {
                                    DictationPhase.LOADING -> "正在加载语音模型…"
                                    DictationPhase.FINISHING -> "正在整理文字…"
                                    else -> "听写中，请说话…"
                                },
                                style = MaterialTheme.typography.labelSmall, color = cs.onSecondaryContainer,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { dictation?.cancel() }) { Text("取消", color = cs.error) }
                            TextButton(onClick = { dictation?.stop() }) { Text("完成") }
                        }
                        if (dictState.visible.isNotBlank()) {
                            Text(
                                dictState.visible,
                                style = MaterialTheme.typography.bodyMedium,
                                color = cs.onSecondaryContainer,
                                modifier = Modifier.heightIn(max = 180.dp).verticalScroll(hudScroll),
                            )
                        }
                    }
                }
            }
            OutlinedTextField(
                value = draft, onValueChange = { draft = it },
                modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 12.dp),
                label = { Text("Markdown 原文") },
                shape = RoundedCornerShape(20.dp),
            )
            // 图片列表在正文下面（同 memos web）。
            if (items.isNotEmpty()) {
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    items.forEachIndexed { i, item ->
                        ImgRow(
                            item = item, index = i, count = items.size,
                            servers = servers, token = token,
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
            // 正文 + 附件图片：图片在 attachments 字段里，不在正文 markdown 中。
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
                RenderedMarkdown(draft.text, Modifier.fillMaxWidth())
                attachments
                    .filter { it.type.startsWith("image/") }
                    .forEach { att ->
                        AttachmentImage(servers, token, att, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), onSaved = onError)
                    }
                // 评论：26.10 起评论就是带 parent 的 memo，没有单独的接口。
                if (existing != null) CommentSection(store, settings, existing, onError)
            }
        }
    }
}

/**
 * 一条备忘的评论区：本地缓存先渲染，再用 `parent == "memos/<id>"` 过滤拉一次新的
 * （ListMemoComments 已删除，评论走 ListMemos）。评论本质就是 memo，所以发/改/删
 * 复用的是备忘那套 ListViewModel 调用（离线时改评论会存成本地草稿，联网后随同步上传）。
 */
@Composable
private fun CommentSection(store: MemoStore, settings: Settings, memo: LocalMemo, onError: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    val vm: ListViewModel = viewModel()
    var comments by remember { mutableStateOf(store.commentsOf(memo.memo.id)) }
    var text by remember { mutableStateOf("") }
    var sending by remember { mutableStateOf(false) }
    var editingId by remember { mutableStateOf<String?>(null) }
    var editText by remember { mutableStateOf("") }
    var confirmDelete by remember { mutableStateOf<LocalMemo?>(null) }
    val cs = MaterialTheme.colorScheme

    fun pull() = scope.launch {
        try {
            withContext(Dispatchers.IO) {
                val api = settings.api()
                val fresh = api.comments(memo.memo.id)
                // 完整列表（没被 page_size 截断）才敢据此丢掉服务器上已删的评论，
                // 否则 web 上删掉的评论会一直挂在 App 里，点删除还会撞 404。
                if (fresh.size < COMMENT_PAGE) {
                    val ids = fresh.map { it.id }.toSet()
                    store.commentsOf(memo.memo.id).filterNot { it.id in ids }.forEach { store.deleteLocal(it.id) }
                }
                fresh.forEach { store.upsert(it) }
                // 父备忘的 commentCount 也要跟着更新，卡片上的徽标才对。
                // 父备忘若已在服务器上被删（web 删的，增量不同步删除），get 会 404：
                // 评论上面已对账为空，跳过徽标更新，别给用户弹吓人的错。
                try {
                    store.upsert(api.get(memo.memo.id))
                } catch (e: ApiException) {
                    if (e.httpCode != 404) throw e
                }
            }
            comments = store.commentsOf(memo.memo.id)
        } catch (e: Exception) {
            onError("评论加载失败：${e.message}")
        }
    }
    LaunchedEffect(memo.memo.id) { pull() }

    Column(Modifier.fillMaxWidth().padding(top = 8.dp)) {
        Text(
            if (comments.isEmpty()) "评论" else "评论 ${comments.size}",
            style = MaterialTheme.typography.labelLarge, color = cs.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
        comments.forEach { c ->
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                    .clip(RoundedCornerShape(16.dp)).background(cs.surfaceContainerLow),
            ) {
                if (editingId == c.id) {
                    OutlinedTextField(
                        value = editText, onValueChange = { editText = it },
                        modifier = Modifier.fillMaxWidth().padding(8.dp), maxLines = 6,
                        label = { Text("Markdown 原文") },
                    )
                } else {
                    RenderedMarkdown(c.memo.content, Modifier.fillMaxWidth())
                }
                Row(
                    Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        c.memo.updateTime.take(16).replace('T', ' ') + if (c.isDraft) " · 草稿未上传" else "",
                        style = MaterialTheme.typography.labelSmall, color = cs.onSurfaceVariant,
                        modifier = Modifier.weight(1f),
                    )
                    if (editingId == c.id) {
                        TextButton(onClick = { editingId = null }) { Text("取消") }
                        TextButton(
                            enabled = editText.isNotBlank(),
                            onClick = {
                                vm.save(store, settings, c, editText.trim()) { r ->
                                    when (r) {
                                        is SaveResult.Saved -> { editingId = null; pull() }
                                        is SaveResult.Failed -> onError(r.message)
                                        else -> Unit // 离线存草稿：缓存里已是新内容，同步时再上传
                                    }
                                }
                            },
                        ) { Text("保存") }
                    } else {
                        TextButton(onClick = { editingId = c.id; editText = c.memo.content }) { Text("编辑") }
                        TextButton(onClick = { confirmDelete = c }) {
                            Text("删除", color = cs.error)
                        }
                    }
                }
            }
        }
        confirmDelete?.let { c ->
            AlertDialog(
                onDismissRequest = { confirmDelete = null },
                confirmButton = {
                    TextButton(onClick = {
                        confirmDelete = null
                        vm.delete(store, settings, c) { r ->
                            if (r is SaveResult.Failed) onError(r.message) else pull() // 父备忘的评论数要跟着降
                        }
                    }) { Text("删除") }
                },
                dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("取消") } },
                text = { Text("删除这条评论？服务器上的也会删除。") },
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            OutlinedTextField(
                value = text, onValueChange = { text = it },
                label = { Text("写评论") }, shape = RoundedCornerShape(16.dp),
                modifier = Modifier.weight(1f), maxLines = 4,
            )
            TextButton(
                enabled = !sending && text.isNotBlank(),
                onClick = {
                    val body = text.trim()
                    sending = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                settings.api().create(body, parent = "memos/${memo.memo.id}")
                            }
                            text = ""
                            pull() // 重新拉评论，父备忘的 commentCount 也跟着更新
                        } catch (e: Exception) {
                            if (e is java.io.IOException || (e is ApiException && e.isGatewayError)) {
                                // 连不上（含后端失联时代理回的 502）就存成本地评论草稿，联网后点“同步”再发（和备忘草稿一条路）。
                                withContext(Dispatchers.IO) { store.insertDraft(body, parent = "memos/${memo.memo.id}") }
                                comments = store.commentsOf(memo.memo.id)
                                text = ""
                                onError("服务器连不上，评论已存为本地草稿，联网后点“同步”发送")
                            } else {
                                onError("评论发送失败：${e.message}")
                            }
                        }
                        sending = false
                    }
                },
            ) { Text(if (sending) "发送中…" else "发送") }
        }
    }
}

/** 编辑态的一行附件：缩略图 + 文件名 + 上移/下移/删除。 */
@Composable
private fun ImgRow(
    item: ImgItem, index: Int, count: Int,
    servers: List<String>, token: String,
    onUp: () -> Unit, onDown: () -> Unit, onRemove: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerLow).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        when (item) {
            is ImgItem.Existing -> ThumbImage(servers, token, item.att)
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
    val cs = MaterialTheme.colorScheme
    val pad = (16 * context.resources.displayMetrics.density).toInt()
    androidx.compose.ui.viewinterop.AndroidView(
        modifier = modifier,
        factory = {
            android.widget.TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
                setTextColor(cs.onSurface.argbInt())
                setLinkTextColor(cs.primary.argbInt())
                setLineSpacing(0f, 1.35f) // 阅读行距，和 Compose 侧 bodyLarge 的观感一致
                setPadding(pad, pad, pad, pad)
                // 默认 TextView 不可选中（长按无选区），仅编辑态的 TextField 能选。
                setTextIsSelectable(true)
                movementMethod = android.text.method.LinkMovementMethod.getInstance()
            }
        },
        update = { tv ->
            tv.setTextColor(cs.onSurface.argbInt())
            tv.setLinkTextColor(cs.primary.argbInt())
            markwon.setMarkdown(tv, markdown.replace("\n", "  \n"))
        },
    )
}

/** Compose Color -> android.graphics.Color 的 int（toColorInt 在新版 Compose 里没了）。 */
internal fun Color.argbInt(): Int = android.graphics.Color.argb(
    (alpha * 255).toInt(), (red * 255).toInt(), (green * 255).toInt(), (blue * 255).toInt(),
)

/** 听写结果插到光标处（有选区则替换），返回新 TextFieldValue。 */
internal fun insertAtCursor(v: TextFieldValue, text: String): TextFieldValue {
    val (newText, pos) = insertInto(v.text, v.selection.start, v.selection.end, text)
    return TextFieldValue(newText, TextRange(pos))
}

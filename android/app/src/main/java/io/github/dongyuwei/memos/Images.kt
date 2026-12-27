package io.github.dongyuwei.memos

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.compose.foundation.Image
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest

/** memos v0.29 附件下载地址规则（见 memos web/src/utils/attachment.ts），需要 PAT。 */
fun attachmentUrl(server: String, att: Attachment): String {
    val fn = URLEncoder.encode(att.filename, "UTF-8").replace("+", "%20")
    return "$server/file/${att.name}/$fn"
}

private fun sha1Hex(s: String): String =
    MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

/**
 * 从 urls（主、备用地址按序）逐个下载到 dest（先写 .tmp 再改名，半截文件不会被当缓存），
 * 一台连不上就试下一台。失败静默：老笔记的图可能已不在服务器上。
 */
fun downloadImage(urls: List<String>, token: String, dest: File) {
    dest.parentFile?.mkdirs() // 缓存目录首次使用时不存在，不建则写 .tmp 直接抛异常
    val tmp = File(dest.absolutePath + ".tmp")
    for (url in urls) {
        try {
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = SERVER_CONNECT_TIMEOUT_MS // 主服务器不通时尽快试备用地址
                readTimeout = 60_000
                setRequestProperty("Authorization", "Bearer $token")
            }
            try {
                // 与 MemosApi 一致：服务器已应答就不再试下一台——404 就是后端没了这个附件，
                // 备用是同一后端、同一 PAT，答案一样，白跑一趟；只有连不上（异常）才换地址。
                // break 而非 return：让循环尾的 .tmp 清理照常执行。
                if (conn.responseCode !in 200..299) break
                conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
                if (tmp.renameTo(dest)) return
                dest.delete()
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            // 试下一台地址
        }
    }
    if (tmp.exists()) tmp.delete()
}

/** 降采样到长边 ≤1080 再解码，防止手机大图（几 MB 的截图）解码卡顿/占爆内存。 */
fun decodeScaled(f: File, maxDim: Int = 1080): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(f.path, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDim) sample *= 2
    bounds.inJustDecodeBounds = false
    bounds.inSampleSize = sample
    return BitmapFactory.decodeFile(f.path, bounds)
}

/**
 * 附件图片：先下载到 filesDir/images 缓存（下载过离线也能看），再显示。
 * 加载失败只占一行小字，不阻塞正文。长按保存原图到系统相册。
 * ponytail: 每张图常驻内存直到页面销毁，
 * 备忘图片量级（个位数/条）够用，真卡了再换 LazyColumn + 按需解码。
 */@Composable
fun AttachmentImage(servers: List<String>, token: String, att: Attachment, modifier: Modifier = Modifier, onSaved: (String) -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val urls = servers.map { attachmentUrl(it, att) }
    // 缓存文件按主地址命名，与是否经备用地址下载无关。
    val cacheFile = File(context.filesDir, "images/${sha1Hex(urls.firstOrNull().orEmpty())}")
    var bitmap by remember(att.name, urls) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(att.name, urls) { mutableStateOf(false) }
    LaunchedEffect(att.name, urls) {
        bitmap = withContext(Dispatchers.IO) {
            if (!cacheFile.exists()) downloadImage(urls, token, cacheFile)
            if (cacheFile.exists()) decodeScaled(cacheFile) else null
        }
        failed = bitmap == null
    }
    val b = bitmap
    if (b != null) {
        val file = cacheFile
        Image(
            bitmap = b.asImageBitmap(),
            contentDescription = att.filename,
            modifier = modifier.fillMaxWidth().aspectRatio(b.width.toFloat() / b.height.toFloat())
                .combinedClickable(onClick = {}, interactionSource = null, indication = null, onLongClick = {
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) { saveToGallery(context, file, att) }
                        onSaved(if (ok) "已保存到相册" else "保存失败")
                    }
                }),
            contentScale = ContentScale.FillWidth,
        )
    } else if (failed) {
        Text(
            "图片加载失败：${att.filename}",
            color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            modifier = modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
}

/** 长按保存：把缓存的原图复制进系统相册 Pictures/memos（MediaStore 插入，无需存储权限）。 */
fun saveToGallery(context: Context, f: File, att: Attachment): Boolean = runCatching {
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, att.filename.ifBlank { "memos_${System.currentTimeMillis()}.jpg" })
        put(MediaStore.Images.Media.MIME_TYPE, att.type.ifBlank { "image/jpeg" })
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/memos")
    }
    val uri = context.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
    uri != null && context.contentResolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out) } } != null
}.getOrDefault(false)

/** 从 content uri 解析显示名和 MIME（图片选择器、分享进来都用）。 */
fun pendingItem(context: Context, uri: Uri): ImgItem.Pending {
    val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "image"
    return ImgItem.Pending(uri, name, context.contentResolver.getType(uri) ?: "image/jpeg")
}

/** 编辑态的一条图片：已在服务器（Existing）或待上传（Pending，系统选择器刚选）。 */
sealed interface ImgItem {
    data class Existing(val att: Attachment) : ImgItem
    data class Pending(val uri: Uri, val name: String, val mime: String) : ImgItem
}

/** 保存时落盘图片：先上传待传的，再 SetMemoAttachments 整体覆盖，最后删掉编辑里移除的附件。 */
fun persistImages(api: MemosApi, memoId: String, items: List<ImgItem>, removed: List<Attachment>, read: (Uri) -> ByteArray) {
    val final = buildList {
        for (it in items) when (it) {
            is ImgItem.Existing -> add(it.att)
            is ImgItem.Pending -> add(api.createAttachment(it.name, it.mime, read(it.uri)))
        }
    }
    api.setMemoAttachments(memoId, final)
    removed.forEach { runCatching { api.deleteAttachment(it.id) } }
}

/** 编辑态缩略图（长边 ≤160），加载/失败时显示占位符。 */
@Composable
fun ThumbImage(servers: List<String>, token: String, att: Attachment, modifier: Modifier = Modifier.size(64.dp)) {
    val context = LocalContext.current
    val urls = servers.map { attachmentUrl(it, att) }
    val cacheFile = File(context.filesDir, "images/${sha1Hex(urls.firstOrNull().orEmpty())}")
    var bmp by remember(att.name, urls) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(att.name, urls) {
        bmp = withContext(Dispatchers.IO) {
            if (!cacheFile.exists()) downloadImage(urls, token, cacheFile)
            if (cacheFile.exists()) decodeScaled(cacheFile, 160) else null
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(bitmap = b.asImageBitmap(), contentDescription = att.filename, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else Text("…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
    }
}

/** 待上传图片的缩略图（直接从选择器 uri 解码）。 */
@Composable
fun UriThumbImage(uri: Uri, modifier: Modifier = Modifier.size(64.dp)) {
    val context = LocalContext.current
    var bmp by remember(uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(uri) {
        bmp = withContext(Dispatchers.IO) {
            runCatching { context.contentResolver.openInputStream(uri)?.use { decodeScaledBytes(it.readBytes()) } }.getOrNull()
        }
    }
    Box(modifier, contentAlignment = Alignment.Center) {
        val b = bmp
        if (b != null) Image(bitmap = b.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else Text("…", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.outline)
    }
}

fun decodeScaledBytes(bytes: ByteArray, maxDim: Int = 160): Bitmap? {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > maxDim) sample *= 2
    return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
}
package io.github.dongyuwei.memos

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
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

/** 下载到 dest（先写 .tmp 再改名，半截文件不会被当缓存）。失败静默：老笔记的图可能已不在服务器上。 */
fun downloadImage(url: String, token: String, dest: File) {
    dest.parentFile?.mkdirs() // 缓存目录首次使用时不存在，不建则写 .tmp 直接抛异常
    val conn = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000
        readTimeout = 60_000
        setRequestProperty("Authorization", "Bearer $token")
    }
    try {
        if (conn.responseCode !in 200..299) return
        val tmp = File(dest.absolutePath + ".tmp")
        conn.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it) } }
        if (!tmp.renameTo(dest)) dest.delete()
    } catch (_: Exception) {
    } finally {
        conn.disconnect()
    }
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
 * 加载失败只占一行小字，不阻塞正文。ponytail: 每张图常驻内存直到页面销毁，
 * 备忘图片量级（个位数/条）够用，真卡了再换 LazyColumn + 按需解码。
 */@Composable
fun AttachmentImage(server: String, token: String, att: Attachment, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    var bitmap by remember(att.name) { mutableStateOf<Bitmap?>(null) }
    var failed by remember(att.name) { mutableStateOf(false) }
    LaunchedEffect(att.name) {
        val url = attachmentUrl(server, att)
        val f = File(context.filesDir, "images/${sha1Hex(url)}")
        bitmap = withContext(Dispatchers.IO) {
            if (!f.exists()) downloadImage(url, token, f)
            if (f.exists()) decodeScaled(f) else null
        }
        failed = bitmap == null
    }
    val b = bitmap
    if (b != null) {
        Image(
            bitmap = b.asImageBitmap(),
            contentDescription = att.filename,
            modifier = modifier.fillMaxWidth().aspectRatio(b.width.toFloat() / b.height.toFloat()),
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
fun ThumbImage(server: String, token: String, att: Attachment, modifier: Modifier = Modifier.size(64.dp)) {
    val context = LocalContext.current
    var bmp by remember(att.name) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(att.name) {
        val url = attachmentUrl(server, att)
        val f = File(context.filesDir, "images/${sha1Hex(url)}")
        bmp = withContext(Dispatchers.IO) {
            if (!f.exists()) downloadImage(url, token, f)
            if (f.exists()) decodeScaled(f, 160) else null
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
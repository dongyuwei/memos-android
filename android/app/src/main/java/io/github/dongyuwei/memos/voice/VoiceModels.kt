package io.github.dongyuwei.memos.voice

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * tinyasr 语音模型管理：filesDir/tinyasr/ 下的解压文件（.tzf/.onnx，库只吃未压缩文件）。
 * 按需下载：.gz 流式 gunzip 到 .part 再改名；GitHub raw 与 HuggingFace 互为镜像，
 * hf-mirror 是国内直连兜底，按序试到通为止。app 打包不带模型（每个 30–38MB）。
 */
object VoiceModels {
    // 固定 revision（tinyasr-app 的 fetch-asr-models.sh 验证过的版本），上游更新不致静默漂移
    private const val GH_REV = "39021c5372df3d311c9968583c60331e03ab097b"
    private const val HF_REV = "7a22af6ecb5b28aab96afb92be6b528b079a4d7d"
    private val bases = listOf(
        "https://raw.githubusercontent.com/dkaraush/tinyasr/$GH_REV/models",
        "https://huggingface.co/TelegramMessenger/TinyASR/resolve/$HF_REV/models",
        "https://hf-mirror.com/TelegramMessenger/TinyASR/resolve/$HF_REV/models",
    )

    const val LANG_ZH = "zh"
    const val LANG_EN = "en"

    fun asrName(lang: String) = if (lang == LANG_ZH) "zh.tzf" else "en-es-it-pt.tzf"
    const val VAD_NAME = "silero_vad.onnx"

    fun dir(context: Context) = File(context.filesDir, "tinyasr")
    fun asrFile(context: Context, lang: String) = File(dir(context), asrName(lang))
    fun vadFile(context: Context) = File(dir(context), VAD_NAME)

    fun installed(context: Context, lang: String): Boolean =
        asrFile(context, lang).length() > 0 && vadFile(context).length() > 0

    /** 已下载模型的总大小（MB，UI 展示用）。 */
    fun sizeMb(context: Context, lang: String): Int =
        ((asrFile(context, lang).length() + vadFile(context).length()) / (1024 * 1024)).toInt()

    /** 阻塞下载（调用方放 IO 协程）；onProgress 0..1，按 .gz 已收字节近似。 */
    fun download(context: Context, lang: String, onProgress: (Float) -> Unit) {
        fetchUnpack(asrName(lang) + ".gz", asrFile(context, lang), onProgress)
        fetchUnpack(VAD_NAME + ".gz", vadFile(context), onProgress)
    }

    private fun fetchUnpack(gzName: String, dest: File, onProgress: (Float) -> Unit) {
        if (dest.length() > 0) return
        dest.parentFile?.mkdirs()
        val part = File(dest.absolutePath + ".part")
        var lastErr: Exception? = null
        for (base in bases) {
            part.delete()
            var conn: HttpURLConnection? = null
            try {
                conn = (URL("$base/$gzName").openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 30_000
                }
                val total = conn.contentLengthLong.takeIf { it > 0 } ?: -1L
                GZIPInputStream(conn.inputStream, 64 * 1024).use { gz ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(128 * 1024)
                        var done = 0L
                        while (true) {
                            val n = gz.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            done += n
                            if (total > 0) onProgress((done.toDouble() / total).toFloat().coerceIn(0f, 1f))
                        }
                    }
                }
                // gzip 流本身带 CRC，截断/损坏会在读时抛异常；到这只剩空文件要防
                if (part.length() == 0L) throw IOException("空文件")
                if (!part.renameTo(dest)) {
                    part.copyTo(dest, overwrite = true)
                    part.delete()
                }
                return
            } catch (e: Exception) {
                lastErr = e
                part.delete()
            } finally {
                conn?.disconnect()
            }
        }
        throw IOException("模型下载失败（GitHub / HuggingFace / 镜像都不可达）：${lastErr?.message ?: "未知错误"}")
    }
}

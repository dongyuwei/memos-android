package io.github.dongyuwei.memos.voice

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.util.concurrent.Executors

enum class DictationPhase { IDLE, LOADING, LISTENING, FINISHING }

/** 听写 HUD 的状态：committed 已定稿、partial 实时未定稿；levels 是波形历史（头 = 最新）。 */
data class DictationUiState(
    val phase: DictationPhase = DictationPhase.IDLE,
    val committed: String = "",
    val partial: String = "",
    val levels: List<Float> = emptyList(),
    val error: String? = null,
)

/**
 * 一次听写会话：AudioRecord 录音 + tinyasr 流式识别。
 * 所有 AudioRecord / native 调用都收在单线程 executor（tinyasr 对象非线程安全；
 * 模型加载线程绑大核后，库起的额外线程继承亲和性）。模型每次会话加载、结束即释放
 * （加载约 45MB 常驻不划算）。UI collect [state] 画 HUD；完成文本经 onFinal 回调。
 */
class DictationController(private val context: Context, private val lang: String) {
    private val exec = Executors.newSingleThreadExecutor { r -> Thread(r, "tinyasr-dictation") }
    private val _state = MutableStateFlow(DictationUiState())
    val state: StateFlow<DictationUiState> = _state

    @Volatile private var stopRequested = false
    @Volatile private var cancelRequested = false
    private var running = false

    fun start(onFinal: (String) -> Unit, onError: (String) -> Unit) {
        synchronized(this) {
            if (running) return
            running = true
        }
        stopRequested = false
        cancelRequested = false
        _state.value = DictationUiState(phase = DictationPhase.LOADING)
        exec.execute { runSession(onFinal, onError) }
    }

    /** 停止收音并把已说的话定稿插入（同再次点 🎤）。 */
    fun stop() {
        stopRequested = true
    }

    /** 取消：本次听写的内容全部丢弃。 */
    fun cancel() {
        cancelRequested = true
        stopRequested = true
    }

    fun dispose() {
        exec.shutdownNow()
    }

    private fun runSession(onFinal: (String) -> Unit, onError: (String) -> Unit) {
        var models = 0L
        var session = 0L
        var record: AudioRecord? = null
        try {
            check(TinyAsrJni.available) { "语音引擎不可用（缺原生库）" }
            check(VoiceModels.installed(context, lang)) { "语音模型未下载：请到 设置 → 语音输入 下载" }

            val out = LongArray(1)
            val err = TinyAsrJni.loadModel(
                VoiceModels.asrFile(context, lang).absolutePath,
                VoiceModels.vadFile(context).absolutePath,
                out,
            )
            models = out[0]
            check(models != 0L) { "模型加载失败：${err ?: "未知错误"}" }

            val code = resolveLangCode(TinyAsrJni.langs(models)?.toList().orEmpty(), lang)
            check(code.isNotEmpty()) { "模型不支持语言 $lang" }
            out[0] = 0
            val sessionErr = TinyAsrJni.sessionNew(models, code, out)
            session = out[0]
            check(session != 0L) { "会话启动失败：${sessionErr ?: "未知错误"}" }

            record = openRecord()
            record.startRecording()
            _state.value = DictationUiState(phase = DictationPhase.LISTENING)
            SoundCues.play(SoundCues.Cue.START)

            var committed = ""
            var levels = emptyList<Float>()
            val buf = FloatArray(CHUNK)
            while (!stopRequested) {
                val n = record.read(buf, 0, CHUNK, AudioRecord.READ_BLOCKING)
                if (n <= 0) continue
                // 音量映射同 mac 版（VoiceSessionController）：level = min(1, rms * 8)
                var sum = 0.0
                for (i in 0 until n) {
                    val v = buf[i]
                    sum += v * v
                }
                val level = kotlin.math.min(1f, (kotlin.math.sqrt(sum / n) * 8f).toFloat())
                levels = listOf(level) + levels.take(MAX_LEVELS - 1) // 头 = 最新，波形右进左出
                val events = TinyAsrJni.sessionPush(session, buf.copyOf(n)) ?: continue
                val t = parseEvents(events)
                if (t.committed.isNotEmpty()) committed += t.committed
                _state.value = _state.value.copy(committed = committed, partial = t.partial, levels = levels)
            }

            if (cancelRequested) {
                onFinal("")
            } else {
                _state.value = _state.value.copy(phase = DictationPhase.FINISHING)
                // finish 的事件里，最后一截未定稿的话会作为 commit 吐出来
                val t = TinyAsrJni.sessionFinish(session)?.let { parseEvents(it) }
                if (t?.committed?.isNotEmpty() == true) committed += t.committed
                _state.value = _state.value.copy(committed = committed, partial = "")
                SoundCues.play(SoundCues.Cue.STOP)
                onFinal(committed)
            }
        } catch (e: Throwable) {
            // Throwable：UnsatisfiedLinkError 之类的库级错误也不能带崩进程，如实报给 UI
            SoundCues.play(SoundCues.Cue.ERROR)
            val msg = e.message ?: e.toString()
            _state.value = DictationUiState(error = msg)
            onError(msg)
        } finally {
            record?.let {
                runCatching { it.stop() }
                it.release()
            }
            if (session != 0L) TinyAsrJni.sessionFree(session)
            if (models != 0L) TinyAsrJni.freeModel(models)
            _state.value = _state.value.copy(phase = DictationPhase.IDLE, partial = "")
            synchronized(this) { running = false }
        }
    }

    @SuppressLint("MissingPermission") // UI 侧先请求 RECORD_AUDIO，未授权时 state 初始化失败走 error
    private fun openRecord(): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        check(minBuf > 0) { "AudioRecord 不可用" }
        return AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_FLOAT,
            minBuf * 4,
        ).also { check(it.state == AudioRecord.STATE_INITIALIZED) { "录音初始化失败（麦克风权限？）" } }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val CHUNK = 1_600 // 100ms
        const val MAX_LEVELS = 72 // 胶囊波形 (330-16)dp / 4.5dp ≈ 70 根，留 2 根余量
    }
}

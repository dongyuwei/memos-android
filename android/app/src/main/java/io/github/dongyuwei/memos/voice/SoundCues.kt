package io.github.dongyuwei.memos.voice

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.sin

/**
 * 听写开始/结束/出错的双音提示音——移植 tinyasr-app 的 VoiceSoundFeedback.m：
 * 现场合成 16-bit PCM（平方正弦包络，两端零值零斜率无爆音），AudioTrack 静态流播放。
 * 音量刻意压低（幅度 0.3 左右），且 chime 只有一两百毫秒，不会被麦克风当成人话。
 */
object SoundCues {
    private const val SAMPLE_RATE = 44100

    enum class Cue { START, STOP, ERROR }

    fun play(cue: Cue) {
        // 独立线程：play 后要等它播完再 release，不占听写线程
        Thread {
            val track = try {
                build(cue)
            } catch (_: Throwable) {
                return@Thread
            }
            runCatching {
                track.play()
                Thread.sleep(300) // 最长 cue ≈ 12ms 前置 + 180ms 音符 + 30ms 尾部
                track.release()
            }
        }.start()
    }

    private fun build(cue: Cue): AudioTrack {
        val tones: List<Pair<Double, Double>>
        val amplitude: Double
        when (cue) {
            Cue.START -> { tones = listOf(587.0 to 0.06, 880.0 to 0.09); amplitude = 0.32 }
            Cue.STOP -> { tones = listOf(740.0 to 0.04, 1175.0 to 0.06); amplitude = 0.30 }
            Cue.ERROR -> { tones = listOf(330.0 to 0.08, 220.0 to 0.10); amplitude = 0.38 }
        }
        val leadIn = (0.012 * SAMPLE_RATE).toInt()
        val tailOut = (0.03 * SAMPLE_RATE).toInt()
        val frames = leadIn + tailOut + tones.sumOf { (it.second * SAMPLE_RATE).toInt() }
        val pcm = ShortArray(frames)
        var offset = leadIn
        for ((freq, dur) in tones) {
            val n = (dur * SAMPLE_RATE).toInt()
            for (i in 0 until n) {
                val t = i.toDouble() / SAMPLE_RATE
                var env = sin(PI * t / dur)
                env *= env
                pcm[offset + i] = (sin(2 * PI * freq * t) * env * amplitude * 32767).toInt().toShort()
            }
            offset += n
        }
        return AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SAMPLE_RATE)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(frames * 2)
            .build()
            .also { it.write(pcm, 0, frames) }
    }
}

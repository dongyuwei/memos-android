package io.github.dongyuwei.memos.voice

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.pow

/**
 * mac 版 tinyasr-app 悬浮胶囊 HUD 的复刻（App/VoiceHUDPanel.m + VoiceTheme.m 的 matrix 皮肤）：
 * 330×36dp 胶囊，左侧音量呼吸圆点（录音橙色发光 / 待机青色），全宽细波形（右进左出），
 * 单行尾随转写文本（已提交青色、partial 半透明、两端渐隐、文字带底色光晕）。
 * 录音时定宽 330dp；加载/整理时胶囊收缩到状态文字宽度（同 mac 的 status 模式）。
 */

// matrix 皮肤（VoiceTheme.m）
private val HudBg = Color(0xFF1B2530)
private val HudBorder = Color(0xFF26343F)
private val HudTranscript = Color(0xFF2BE4C0)
private val HudWaveform = Color(0xFF7E8D9B)
private val HudRecord = Color(0xFFF2740B)

// 文字光晕：底色 @0.92、blur 4（VoiceHUDTextHaloShadow）
private val HudTextHalo = Shadow(color = Color(0xEA1B2530), offset = Offset.Zero, blurRadius = 4f)

private const val CAPSULE_WIDTH_DP = 330
private const val CAPSULE_HEIGHT_DP = 36

@Composable
fun DictationHud(state: DictationUiState, onCancel: () -> Unit, onDone: () -> Unit, modifier: Modifier = Modifier) {
    val recording = state.phase == DictationPhase.LISTENING
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Capsule(state, recording)
        // mac 上靠热键停止；手机上给两个不抢戏的小按钮
        Row {
            TextButton(onClick = onCancel) { Text("取消", color = Color(0xFFB0CCC7), style = TextStyle(shadow = HudTextHalo)) }
            TextButton(onClick = onDone) { Text("完成", color = HudTranscript, style = TextStyle(shadow = HudTextHalo)) }
        }
    }
}

@Composable
private fun Capsule(state: DictationUiState, recording: Boolean) {
    Box(
        Modifier
            .then(
                if (recording) Modifier.width(CAPSULE_WIDTH_DP.dp)
                else Modifier.widthIn(min = 180.dp, max = 560.dp) // status 模式：随文字收缩（同 mac）
            )
            .height(CAPSULE_HEIGHT_DP.dp)
            .clip(CapsuleShape)
            .drawBehind {
                drawRoundRect(HudBg, cornerRadius = CornerRadius(size.height / 2f))
                drawRoundRect(HudBorder, style = Stroke(1.dp.toPx()), cornerRadius = CornerRadius(size.height / 2f))
            },
    ) {
        if (recording) {
            Waveform(state.levels, Modifier.matchParentSize().padding(horizontal = 8.dp))
        }
        Orb(recording, state.levels.firstOrNull() ?: 0f, Modifier.align(Alignment.CenterStart).offset(x = 12.dp))
        Transcript(state, recording, Modifier.align(Alignment.CenterStart).padding(start = 48.dp, end = 14.dp))
    }
}

private val CapsuleShape = RoundedCornerShape(percent = 50)

/** 密集细波形：bar 1.5dp、pitch 4.5dp，最新在右端向左排；高度 = 2.5 + 20 × barGain(level)。 */
@Composable
private fun Waveform(levels: List<Float>, modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val pitch = 4.5.dp.toPx()
        val barW = 1.5.dp.toPx()
        val columns = ceil(size.width / pitch).toInt() + 2
        val active = HudWaveform.copy(alpha = 0.62f)
        val idle = HudWaveform.copy(alpha = 0.28f)
        for (i in 0 until columns) {
            val x = size.width - barW - i * pitch
            if (x + barW < 0 || x > size.width) continue
            val lv = levels.getOrNull(i) ?: 0f
            val gain = min(1.0, lv.toDouble().pow(0.95) * 0.85) // VoiceWaveformBarHeight(lv, 0, 1)
            val barH = 2.5.dp.toPx() + 20.dp.toPx() * gain.toFloat()
            drawRoundRect(
                if (lv > 0.06f) active else idle,
                topLeft = Offset(x, (size.height - barH) / 2f),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(barW / 2f),
            )
        }
    }
}

/** 左侧圆点：录音 = 橙色发光（辉光半径随音量呼吸）+ 外扩环；待机/整理 = 青色小点 + 柔光。 */
@Composable
private fun Orb(recording: Boolean, level: Float, modifier: Modifier = Modifier) {
    Canvas(modifier.size(24.dp)) {
        val c = center
        if (recording) {
            val glowR = 13.dp.toPx() + 3.dp.toPx() * level
            drawCircle(
                Brush.radialGradient(
                    listOf(HudRecord.copy(alpha = 0.34f), HudRecord.copy(alpha = 0.10f), HudRecord.copy(alpha = 0f)),
                    center = c, radius = glowR,
                ),
                radius = glowR, center = c,
            )
            drawCircle(HudRecord.copy(alpha = 0.26f), radius = 10.5.dp.toPx() + level.dp.toPx(), center = c, style = Stroke(1.dp.toPx()))
            drawCircle(HudRecord, radius = 5.2.dp.toPx(), center = c)
        } else {
            drawCircle(
                Brush.radialGradient(
                    listOf(HudTranscript.copy(alpha = 0.28f), HudTranscript.copy(alpha = 0f)),
                    center = c, radius = 11.dp.toPx(),
                ),
                radius = 11.dp.toPx(), center = c,
            )
            drawCircle(HudTranscript, radius = 4.5.dp.toPx(), center = c)
        }
    }
}

@Composable
private fun Transcript(state: DictationUiState, recording: Boolean, modifier: Modifier = Modifier) {
    if (state.committed.isEmpty() && state.partial.isEmpty()) {
        Text(
            when (state.phase) {
                DictationPhase.LOADING -> "正在加载语音模型…"
                DictationPhase.FINISHING -> "正在整理文字…"
                else -> "听写中，请说话…"
            },
            color = HudTranscript.copy(alpha = 0.85f),
            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, shadow = HudTextHalo),
            maxLines = 1,
            modifier = modifier,
        )
        return
    }
    val scroll = rememberScrollState()
    LaunchedEffect(state.committed, state.partial) { scroll.scrollTo(scroll.maxValue) } // 尾随：永远看最新
    // 已提交青色实色，partial 用 accent 78%（同 mac），中间的连接空格也按拼接规则算
    val styled = remember(state.committed, state.partial) {
        buildAnnotatedString {
            if (state.committed.isNotEmpty()) {
                withStyle(SpanStyle(color = HudTranscript)) { append(state.committed) }
            }
            if (state.committed.isNotEmpty() && state.partial.isNotEmpty()) {
                withStyle(SpanStyle(color = HudTranscript.copy(alpha = 0.78f))) { append(joinPieces(state.committed, state.partial)) }
            }
            if (state.partial.isNotEmpty()) {
                withStyle(SpanStyle(color = HudTranscript.copy(alpha = 0.78f))) { append(state.partial) }
            }
        }
    }
    Box(
        modifier
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen } // DstIn 渐隐要在同一层里合成
            .drawWithContent {
                drawContent()
                if (scroll.maxValue > 0) { // 只有文字超宽才渐隐两端（lead 14dp / trail 10dp，同 mac）
                    val lead = 14.dp.toPx()
                    val trail = 10.dp.toPx()
                    drawRect(
                        Brush.horizontalGradient(listOf(Color.Transparent, Color.White), startX = 0f, endX = lead),
                        size = Size(lead, size.height), blendMode = BlendMode.DstIn,
                    )
                    drawRect(
                        Brush.horizontalGradient(listOf(Color.White, Color.Transparent), startX = size.width - trail, endX = size.width),
                        size = Size(trail, size.height), blendMode = BlendMode.DstIn,
                    )
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Text(
            styled,
            maxLines = 1,
            softWrap = false,
            style = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, shadow = HudTextHalo),
            modifier = Modifier.horizontalScroll(scroll),
        )
    }
}

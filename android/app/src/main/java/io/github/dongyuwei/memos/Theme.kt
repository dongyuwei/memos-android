package io.github.dongyuwei.memos

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 配色：暖纸白 + 深青绿主色 + 琥珀点缀，暗色是同色系的墨绿灰。
 * 不用 Material You 动态取色——备忘本要的是每次打开都长一个样。
 */
private val PaperLight = lightColorScheme(
    primary = Color(0xFF12695C), onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFA6EFDC), onPrimaryContainer = Color(0xFF00201B),
    secondary = Color(0xFF4A6360), onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFCCE8E3), onSecondaryContainer = Color(0xFF061F1D),
    tertiary = Color(0xFF8A5100), onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFFDCBE), onTertiaryContainer = Color(0xFF2C1700),
    error = Color(0xFFBA1A1A), onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6), onErrorContainer = Color(0xFF410002),
    background = Color(0xFFFAF7F2), onBackground = Color(0xFF1B1C19),
    surface = Color(0xFFFAF7F2), onSurface = Color(0xFF1B1C19),
    surfaceVariant = Color(0xFFDBE5E0), onSurfaceVariant = Color(0xFF404945),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFF3F0E9),
    surfaceContainer = Color(0xFFEDEAE2),
    surfaceContainerHigh = Color(0xFFE7E4DC),
    surfaceContainerHighest = Color(0xFFE1DED6),
    outline = Color(0xFF707975), outlineVariant = Color(0xFFBFC9C4),
    inverseSurface = Color(0xFF2F312E), inverseOnSurface = Color(0xFFF1F1EC),
    inversePrimary = Color(0xFF88D8C5), scrim = Color(0xFF000000),
)

private val InkDark = darkColorScheme(
    primary = Color(0xFF88D8C5), onPrimary = Color(0xFF00382F),
    primaryContainer = Color(0xFF005046), onPrimaryContainer = Color(0xFFA6EFDC),
    secondary = Color(0xFFB0CCC7), onSecondary = Color(0xFF1B3532),
    secondaryContainer = Color(0xFF324B48), onSecondaryContainer = Color(0xFFCCE8E3),
    tertiary = Color(0xFFF3B874), onTertiary = Color(0xFF4A2800),
    tertiaryContainer = Color(0xFF693C00), onTertiaryContainer = Color(0xFFFFDCBE),
    error = Color(0xFFFFB4AB), onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A), onErrorContainer = Color(0xFFFFDAD6),
    background = Color(0xFF111412), onBackground = Color(0xFFE1E3DE),
    surface = Color(0xFF111412), onSurface = Color(0xFFE1E3DE),
    surfaceVariant = Color(0xFF404945), onSurfaceVariant = Color(0xFFBFC9C4),
    surfaceContainerLowest = Color(0xFF0B0E0C),
    surfaceContainerLow = Color(0xFF191C1A),
    surfaceContainer = Color(0xFF1D201E),
    surfaceContainerHigh = Color(0xFF272B28),
    surfaceContainerHighest = Color(0xFF323633),
    outline = Color(0xFF8A938E), outlineVariant = Color(0xFF404945),
    inverseSurface = Color(0xFFE1E3DE), inverseOnSurface = Color(0xFF2F312E),
    inversePrimary = Color(0xFF12695C), scrim = Color(0xFF000000),
)

/** 字号整体上调、正文行高放宽到 ~1.6：备忘是拿来读的，不是拿来塞的。 */
private val PaperType = Typography(
    headlineMedium = TextStyle(fontSize = 28.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.5).sp, lineHeight = 36.sp),
    headlineSmall = TextStyle(fontSize = 23.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.25).sp, lineHeight = 30.sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp, lineHeight = 28.sp),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp, lineHeight = 22.sp),
    titleSmall = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.1.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontSize = 16.5.sp, letterSpacing = 0.15.sp, lineHeight = 26.sp),
    bodyMedium = TextStyle(fontSize = 14.sp, letterSpacing = 0.2.sp, lineHeight = 21.sp),
    bodySmall = TextStyle(fontSize = 12.5.sp, letterSpacing = 0.3.sp, lineHeight = 18.sp),
    labelLarge = TextStyle(fontSize = 14.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 0.1.sp),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.4.sp, lineHeight = 15.sp),
)

@Composable
fun MemosTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = if (isSystemInDarkTheme()) InkDark else PaperLight,
        typography = PaperType,
        content = content,
    )
}
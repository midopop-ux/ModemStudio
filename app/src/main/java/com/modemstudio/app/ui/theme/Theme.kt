package com.modemstudio.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

@Immutable
data class ModemSemanticColors(
    val good: Color,
    val goodSoft: Color,
    val warning: Color,
    val warningSoft: Color,
    val info: Color,
    val infoSoft: Color,
    val neutral: Color,
    val neutralSoft: Color,
    val border: Color,
    val codeBg: Color
)

private val DarkSemanticColors = ModemSemanticColors(
    good = Color(0xFF4ADE80),
    goodSoft = Color(0xFF102A1E),
    warning = Color(0xFFFBBF24),
    warningSoft = Color(0xFF2D210B),
    info = Color(0xFF60A5FA),
    infoSoft = Color(0xFF11233B),
    neutral = Color(0xFF9CA3AF),
    neutralSoft = Color(0xFF181D29),
    border = Color(0xFF222938),
    codeBg = Color(0xFF0D1119)
)

private val LightSemanticColors = ModemSemanticColors(
    good = Color(0xFF15803D),
    goodSoft = Color(0xFFE7F7ED),
    warning = Color(0xFFB45309),
    warningSoft = Color(0xFFFEF3DC),
    info = Color(0xFF1D4ED8),
    infoSoft = Color(0xFFE8F0FE),
    neutral = Color(0xFF4B5563),
    neutralSoft = Color(0xFFF1F4F9),
    border = Color(0xFFE2E8F0),
    codeBg = Color(0xFFF1F5F9)
)

private val FallbackDarkColors = darkColorScheme(
    primary = Color(0xFF38BDF8),
    onPrimary = Color(0xFF062033),
    primaryContainer = Color(0xFF0E3A5A),
    onPrimaryContainer = Color(0xFFD8F3FF),
    secondary = Color(0xFF818CF8),
    onSecondary = Color(0xFF131542),
    secondaryContainer = Color(0xFF1F2554),
    onSecondaryContainer = Color(0xFFE0E7FF),
    background = Color(0xFF0B0E14),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF121620),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1A202E),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF2B3447),
    outlineVariant = Color(0xFF202736)
)

private val FallbackLightColors = lightColorScheme(
    primary = Color(0xFF0F766E),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFCCFBF1),
    onPrimaryContainer = Color(0xFF042F2E),
    secondary = Color(0xFF2563EB),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFDBEAFE),
    onSecondaryContainer = Color(0xFF1E3A8A),
    background = Color(0xFFF6F8FB),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFEDF1F7),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E8F0)
)

private val ModemTypography = Typography(
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.1).sp
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.SemiBold
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    bodySmall = TextStyle(
        fontSize = 12.5.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium
    )
)

val LocalModemColors = staticCompositionLocalOf { DarkSemanticColors }

val modemColors: ModemSemanticColors
    @Composable
    get() = LocalModemColors.current

@Composable
fun ModemStudioTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val baseScheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (darkTheme) FallbackDarkColors else FallbackLightColors
    }

    // Keep neutral true-dark or clean cool-white surfaces even when dynamic wallpaper accents apply
    val scheme = if (darkTheme) {
        baseScheme.copy(
            background = Color(0xFF0B0E14),
            onBackground = Color(0xFFF1F5F9),
            surface = Color(0xFF121620),
            onSurface = Color(0xFFF1F5F9),
            surfaceContainerLowest = Color(0xFF0B0E14),
            surfaceContainerLow = Color(0xFF10141D),
            surfaceContainer = Color(0xFF141925),
            surfaceContainerHigh = Color(0xFF19202F),
            surfaceContainerHighest = Color(0xFF1F2738),
            surfaceVariant = Color(0xFF1A202E),
            onSurfaceVariant = Color(0xFF94A3B8),
            outline = Color(0xFF2B3447),
            outlineVariant = Color(0xFF202736)
        )
    } else {
        baseScheme.copy(
            background = Color(0xFFF6F8FB),
            onBackground = Color(0xFF0F172A),
            surface = Color(0xFFFFFFFF),
            onSurface = Color(0xFF0F172A),
            surfaceContainerLowest = Color(0xFFFFFFFF),
            surfaceContainerLow = Color(0xFFF9FAFC),
            surfaceContainer = Color(0xFFF1F5F9),
            surfaceContainerHigh = Color(0xFFEAEFF6),
            surfaceContainerHighest = Color(0xFFE2E8F0),
            surfaceVariant = Color(0xFFEDF1F7),
            onSurfaceVariant = Color(0xFF475569),
            outline = Color(0xFFCBD5E1),
            outlineVariant = Color(0xFFE2E8F0)
        )
    }

    val semantic = if (darkTheme) DarkSemanticColors else LightSemanticColors
    CompositionLocalProvider(LocalModemColors provides semantic) {
        MaterialTheme(
            colorScheme = scheme,
            typography = ModemTypography,
            content = content
        )
    }
}

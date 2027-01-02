package com.raceanime.dayplay.ui.theme

import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object DayPlayColors {
    // ArchiveTune / Echo Nightly obsidian-violet tonal palette
    val BgAurora = Color(0xFF09090D)
    val BgOled = Color(0xFF000000)
    val Surface = Color(0xFF111118)
    val SurfaceHigh = Color(0xFF1A1A24)
    val SurfaceContainer = Color(0xFF14141D)
    val SurfaceContainerHigh = Color(0xFF1E1E2B)
    val GlassFill = Color(0xF5151520)
    val GlassBorder = Color(0x2BFFFFFF)
    val Accent = Color(0xFFA78BFA)
    val AccentAlt = Color(0xFF38BDF8)
    val Teal = Color(0xFF34D399)
    val Danger = Color(0xFFFB7185)
    val Warning = Color(0xFFFBBF24)
    val TextPrimary = Color(0xFFF8FAFC)
    val TextSecondary = Color(0xFFA1A1B5)
}

private val AuroraDarkScheme = darkColorScheme(
    primary = DayPlayColors.Accent,
    onPrimary = Color(0xFF190B36),
    primaryContainer = Color(0xFF2D1F52),
    onPrimaryContainer = Color(0xFFEDE9FE),
    secondary = DayPlayColors.AccentAlt,
    onSecondary = Color(0xFF041D2E),
    tertiary = DayPlayColors.Teal,
    onTertiary = Color(0xFF042219),
    background = DayPlayColors.BgAurora,
    onBackground = DayPlayColors.TextPrimary,
    surface = DayPlayColors.Surface,
    onSurface = DayPlayColors.TextPrimary,
    surfaceVariant = DayPlayColors.SurfaceHigh,
    onSurfaceVariant = DayPlayColors.TextSecondary,
    error = DayPlayColors.Danger,
    onError = Color(0xFF2D0A10),
    outline = DayPlayColors.GlassBorder,
    outlineVariant = Color(0x1AFFFFFF),
)

private val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(14.dp),
    medium = RoundedCornerShape(20.dp),
    large = RoundedCornerShape(26.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private val ExpressiveTypography = Typography(
    displaySmall = TextStyle(fontSize = 32.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.8).sp),
    headlineMedium = TextStyle(fontSize = 25.sp, fontWeight = FontWeight.ExtraBold, letterSpacing = (-0.5).sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    titleMedium = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.SemiBold, letterSpacing = (-0.1).sp),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium, letterSpacing = 0.2.sp),
)

@Composable
fun DayPlayTheme(
    oledBlack: Boolean = false,
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val base = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        dynamicDarkColorScheme(context)
    } else {
        AuroraDarkScheme
    }
    val scheme = if (oledBlack) {
        base.copy(
            background = DayPlayColors.BgOled,
            onBackground = DayPlayColors.TextPrimary,
            surface = Color(0xFF0A0A0E),
            onSurface = DayPlayColors.TextPrimary,
            surfaceVariant = Color(0xFF15151C),
            onSurfaceVariant = Color(0xFFA8A8BD),
            surfaceContainer = Color(0xFF0E0E14),
            surfaceContainerHigh = Color(0xFF17171F),
        )
    } else {
        base.copy(
            background = DayPlayColors.BgAurora,
            surface = DayPlayColors.Surface,
            surfaceVariant = DayPlayColors.SurfaceHigh,
            onBackground = DayPlayColors.TextPrimary,
            onSurface = DayPlayColors.TextPrimary,
            onSurfaceVariant = DayPlayColors.TextSecondary,
            surfaceContainer = DayPlayColors.SurfaceContainer,
            surfaceContainerHigh = DayPlayColors.SurfaceContainerHigh,
        )
    }
    MaterialTheme(
        colorScheme = scheme,
        shapes = ExpressiveShapes,
        typography = ExpressiveTypography,
    ) {
        // Provide LocalContentColor globally so Text/Icon outside Surface never fall back to Color.Black!
        CompositionLocalProvider(LocalContentColor provides scheme.onBackground) {
            content()
        }
    }
}

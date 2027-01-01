package com.raceanime.dayplay.ui.theme

import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object DayPlayColors {
    val BgAurora = Color(0xFF070B14)
    val BgOled = Color(0xFF000000)
    val Surface = Color(0xFF0D1424)
    val SurfaceHigh = Color(0xFF152038)
    val GlassFill = Color(0xB8111A2E)
    val GlassBorder = Color(0x2BFFFFFF)
    val Accent = Color(0xFF38BDF8)
    val AccentAlt = Color(0xFF818CF8)
    val Teal = Color(0xFF2DD4BF)
    val Danger = Color(0xFFFB7185)
    val Warning = Color(0xFFFBBF24)
    val TextPrimary = Color(0xFFF1F5F9)
    val TextSecondary = Color(0xFF94A3B8)
}

private val AuroraDarkScheme = darkColorScheme(
    primary = DayPlayColors.Accent,
    onPrimary = Color(0xFF04131E),
    primaryContainer = Color(0xFF0C3552),
    onPrimaryContainer = DayPlayColors.TextPrimary,
    secondary = DayPlayColors.AccentAlt,
    onSecondary = Color(0xFF0F1035),
    tertiary = DayPlayColors.Teal,
    background = DayPlayColors.BgAurora,
    onBackground = DayPlayColors.TextPrimary,
    surface = DayPlayColors.Surface,
    onSurface = DayPlayColors.TextPrimary,
    surfaceVariant = DayPlayColors.SurfaceHigh,
    onSurfaceVariant = DayPlayColors.TextSecondary,
    error = DayPlayColors.Danger,
    outline = DayPlayColors.GlassBorder,
)

private val ExpressiveShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp),
)

private val ExpressiveTypography = Typography(
    displaySmall = TextStyle(fontSize = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.5).sp),
    headlineMedium = TextStyle(fontSize = 24.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.3).sp),
    titleLarge = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.SemiBold),
    titleMedium = TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
    bodyLarge = TextStyle(fontSize = 15.sp, fontWeight = FontWeight.Normal),
    bodyMedium = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.Normal),
    labelLarge = TextStyle(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
    labelSmall = TextStyle(fontSize = 11.sp, fontWeight = FontWeight.Medium),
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
        base.copy(background = DayPlayColors.BgOled, surface = Color(0xFF0A0A0C))
    } else {
        base
    }
    MaterialTheme(
        colorScheme = scheme,
        shapes = ExpressiveShapes,
        typography = ExpressiveTypography,
        content = content,
    )
}

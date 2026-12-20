package com.enwave.music.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

object EnwaveColors {
    val Background = Color(0xFF000000)
    val Surface = Color(0xFF101010)
    val SurfaceElevated = Color(0xFF141414)
    val SurfaceHigh = Color(0xFF1A1A1A)
    val Border = Color(0xFF242424)
    // Pure black & monochrome studio palette (WCAG AAA contrast)
    val Accent = Color(0xFFFFFFFF)
    val AccentSecondary = Color(0xFFD4D4D4)
    val OnAccent = Color(0xFF000000)
    val StatusHighlight = Color(0xFFFAFAFA)
    val Amber = Color(0xFFF59E0B)
    val Rose = Color(0xFFF43F5E)
    val Cyan = Color(0xFFD4D4D4)
    val TextPrimary = Color(0xFFFAFAFA)
    val TextSecondary = Color(0xFFA1A1A1)
    val TextMuted = Color(0xFF737373)
}

private val EnwaveColorScheme = darkColorScheme(
    primary = EnwaveColors.Accent,
    onPrimary = EnwaveColors.OnAccent,
    secondary = EnwaveColors.AccentSecondary,
    onSecondary = EnwaveColors.OnAccent,
    background = EnwaveColors.Background,
    onBackground = EnwaveColors.TextPrimary,
    surface = EnwaveColors.Surface,
    onSurface = EnwaveColors.TextPrimary,
    surfaceVariant = EnwaveColors.SurfaceElevated,
    onSurfaceVariant = EnwaveColors.TextSecondary,
    outline = EnwaveColors.Border,
    error = EnwaveColors.Rose
)

private val EnwaveTypography = Typography(
    headlineMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        letterSpacing = (-0.4).sp
    ),
    titleLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        letterSpacing = (-0.2).sp
    ),
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 13.sp,
        lineHeight = 18.sp
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

@Composable
fun EnwaveTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = EnwaveColorScheme,
        typography = EnwaveTypography,
        content = content
    )
}

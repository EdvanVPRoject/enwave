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
    val Surface = Color(0xFF0E0E11)
    val SurfaceElevated = Color(0xFF16161B)
    val SurfaceHigh = Color(0xFF1F1F26)
    val Border = Color(0xFF26262E)
    val Accent = Color(0xFF1DB954)
    val Emerald = Color(0xFF4ADE80)
    val Amber = Color(0xFFF59E0B)
    val Rose = Color(0xFFF43F5E)
    val Cyan = Color(0xFF38BDF8)
    val TextPrimary = Color(0xFFFAFAFA)
    val TextSecondary = Color(0xFFA1A1AA)
    val TextMuted = Color(0xFF71717A)
}

private val EnwaveColorScheme = darkColorScheme(
    primary = EnwaveColors.Accent,
    onPrimary = Color.Black,
    secondary = EnwaveColors.Emerald,
    onSecondary = Color.Black,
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

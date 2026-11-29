package com.cutline.app.ui.theme

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val CutlineDarkColorScheme = darkColorScheme(
    primary = Color(0xFFD8DEE9),
    onPrimary = Color(0xFF111317),
    primaryContainer = Color(0xFF2B3038),
    onPrimaryContainer = Color(0xFFECEFF4),
    secondary = Color(0xFFA0A8B5),
    onSecondary = Color(0xFF16181D),
    secondaryContainer = Color(0xFF22262D),
    onSecondaryContainer = Color(0xFFD8DEE9),
    tertiary = Color(0xFF8FA3B8),
    onTertiary = Color(0xFF13181F),
    tertiaryContainer = Color(0xFF232B35),
    onTertiaryContainer = Color(0xFFD4E0EC),
    background = Color(0xFF0F1012),
    onBackground = Color(0xFFECEDF0),
    surface = Color(0xFF131518),
    onSurface = Color(0xFFECEDF0),
    surfaceVariant = Color(0xFF1D2025),
    onSurfaceVariant = Color(0xFF9CA3AF),
    surfaceContainerLowest = Color(0xFF0C0D0F),
    surfaceContainerLow = Color(0xFF16181C),
    surfaceContainer = Color(0xFF1B1E23),
    surfaceContainerHigh = Color(0xFF22262C),
    surfaceContainerHighest = Color(0xFF2A2E36),
    outline = Color(0xFF363B44),
    outlineVariant = Color(0xFF252930),
    error = Color(0xFFE07A7A),
    onError = Color(0xFF2B0B0B),
    errorContainer = Color(0xFF441B1B),
    onErrorContainer = Color(0xFFF6D5D5),
)

private val CutlineTypography = Typography(
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 26.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.2).sp,
    ),
    titleMedium = TextStyle(
        fontSize = 16.sp,
        lineHeight = 22.sp,
        fontWeight = FontWeight.Medium,
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium,
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Normal,
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum",
    ),
)

@Composable
fun CutlineTheme(
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colorScheme = if (dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        dynamicDarkColorScheme(LocalContext.current)
    } else {
        CutlineDarkColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = CutlineTypography,
        content = content,
    )
}

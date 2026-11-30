package com.cutline.app.ui.theme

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

/**
 * 4-level dark Pro Editor surface tokens + subtle 1dp borders and crisp monochrome accent.
 */
object CutlinePalette {
    val BgCanvas = Color(0xFF09090B)
    val SurfacePanel = Color(0xFF121216)
    val SurfaceCard = Color(0xFF1A1A20)
    val SurfaceRaised = Color(0xFF24242C)
    val BorderSubtle = Color(0xFF2A2A33)
    val AccentPrimary = Color(0xFFF4F4F7)
    val TextPrimary = Color(0xFFF4F4F7)
    val TextSecondary = Color(0xFF9494A3)
    val TextMuted = Color(0xFF626270)
    val ClipChipOverlay = Color(0x9909090B)
    val WorkAreaAccent = Color(0xFF6BA6FF)
}

object CutlineRadius {
    val Clip = 6.dp
    val Pill = 10.dp
    val Card = 14.dp
    val SheetTop = 20.dp
    val SheetTopShape = RoundedCornerShape(topStart = SheetTop, topEnd = SheetTop)
}

private val CutlineShapes = Shapes(
    extraSmall = RoundedCornerShape(CutlineRadius.Clip),
    small = RoundedCornerShape(CutlineRadius.Pill),
    medium = RoundedCornerShape(CutlineRadius.Card),
    large = RoundedCornerShape(16.dp),
    extraLarge = RoundedCornerShape(CutlineRadius.SheetTop),
)

private val CutlineDarkColorScheme = darkColorScheme(
    primary = CutlinePalette.AccentPrimary,
    onPrimary = CutlinePalette.BgCanvas,
    primaryContainer = CutlinePalette.SurfaceRaised,
    onPrimaryContainer = CutlinePalette.TextPrimary,
    secondary = CutlinePalette.TextSecondary,
    onSecondary = CutlinePalette.BgCanvas,
    secondaryContainer = CutlinePalette.SurfaceCard,
    onSecondaryContainer = CutlinePalette.TextPrimary,
    tertiary = CutlinePalette.WorkAreaAccent,
    onTertiary = CutlinePalette.BgCanvas,
    tertiaryContainer = Color(0xFF1A2538),
    onTertiaryContainer = Color(0xFFD6E6FF),
    background = CutlinePalette.BgCanvas,
    onBackground = CutlinePalette.TextPrimary,
    surface = CutlinePalette.SurfacePanel,
    onSurface = CutlinePalette.TextPrimary,
    surfaceVariant = CutlinePalette.SurfaceCard,
    onSurfaceVariant = CutlinePalette.TextSecondary,
    surfaceContainerLowest = CutlinePalette.BgCanvas,
    surfaceContainerLow = CutlinePalette.SurfacePanel,
    surfaceContainer = CutlinePalette.SurfaceCard,
    surfaceContainerHigh = CutlinePalette.SurfaceRaised,
    surfaceContainerHighest = Color(0xFF2D2D36),
    outline = Color(0xFF3A3A46),
    outlineVariant = CutlinePalette.BorderSubtle,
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
        shapes = CutlineShapes,
        typography = CutlineTypography,
        content = content,
    )
}

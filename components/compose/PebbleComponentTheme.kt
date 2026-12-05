package com.pebblepile.android

import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontSynthesis
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp

/** Android roles from assets/design-tokens.json. Ordinary controls share the page surface. */
@Immutable
data class PebblePalette(
    val dark: Boolean = false,
    val Sand: Color = Color(0xFFF5F3EB),
    val Content: Color = Color(0xFFFFFDF7),
    val SurfaceMuted: Color = Color(0xFFECECE3),
    val Hover: Color = Color(0xFFE6E8DE),
    val Ink: Color = Color(0xFF222C24),
    val Muted: Color = Color(0xFF5E6B5D),
    val Moss: Color = Color(0xFF536D58),
    val MossSoft: Color = Color(0xFFE3EBDD),
    val MossHover: Color = Color(0xFF465E4B),
    val MossPressed: Color = Color(0xFF36503D),
    val Focus: Color = Color(0xFF365B44),
    val Outline: Color = Color(0xFF788374),
    val Border: Color = Color(0xFFDADDD2),
    val Danger: Color = Color(0xFF934C47),
    val DangerSoft: Color = Color(0xFFF5E6E2),
    val Warning: Color = Color(0xFF775C29),
    val WarningSoft: Color = Color(0xFFF3EAD2),
    val Success: Color = Color(0xFF3E6246),
    val SuccessSoft: Color = Color(0xFFE5EFE2),
    val Info: Color = Color(0xFF3C6470),
    val InfoSoft: Color = Color(0xFFE6EEF0),
    val ProcessingDot: Color = Color(0xFFAA821D),
    val Scrim: Color = Color(0x52222C24),
) {
    val pageMargin @Composable get() = if (LocalConfiguration.current.screenWidthDp <= 360) 16.dp else 20.dp
}

internal val dayPalette = PebblePalette()
internal val nightPalette = PebblePalette(
    dark = true,
    Sand = Color(0xFF202520),
    Content = Color(0xFF292F29),
    SurfaceMuted = Color(0xFF30382F),
    Hover = Color(0xFF374438),
    Ink = Color(0xFFF1F0E5),
    Muted = Color(0xFFB4C0AE),
    Moss = Color(0xFFA8C9A8),
    MossSoft = Color(0xFF334638),
    MossHover = Color(0xFFBAD8B7),
    MossPressed = Color(0xFFB0D2AC),
    Focus = Color(0xFFBCDFBA),
    Outline = Color(0xFF8EA08B),
    Border = Color(0xFF414D40),
    Danger = Color(0xFFF0A69B),
    DangerSoft = Color(0xFF452F2E),
    Warning = Color(0xFFE9C574),
    WarningSoft = Color(0xFF403922),
    Success = Color(0xFFAACD9B),
    SuccessSoft = Color(0xFF2F402F),
    Info = Color(0xFF9AC9D4),
    InfoSoft = Color(0xFF293C41),
    ProcessingDot = Color(0xFFE9C574),
    Scrim = Color(0x990D120F),
)
private val LocalPebblePalette = staticCompositionLocalOf { dayPalette }
val PebbleVisuals: PebblePalette
    @Composable @ReadOnlyComposable get() = LocalPebblePalette.current

private fun PebblePalette.materialColors(): ColorScheme =
    (if (dark) darkColorScheme() else lightColorScheme()).copy(
        primary = Moss, onPrimary = Content, primaryContainer = MossSoft, onPrimaryContainer = MossPressed,
        secondary = Muted, onSecondary = Content, secondaryContainer = SurfaceMuted, onSecondaryContainer = Ink,
        tertiary = Warning, onTertiary = Content, tertiaryContainer = WarningSoft, onTertiaryContainer = Warning,
        background = Sand, onBackground = Ink, surface = Sand, onSurface = Ink,
        surfaceVariant = SurfaceMuted, onSurfaceVariant = Muted, surfaceTint = Moss,
        surfaceBright = Content, surfaceDim = SurfaceMuted, surfaceContainerLowest = Content,
        surfaceContainerLow = Sand, surfaceContainer = Sand, surfaceContainerHigh = Sand, surfaceContainerHighest = SurfaceMuted,
        outline = Outline, outlineVariant = Border, error = Danger, onError = Content,
        errorContainer = DangerSoft, onErrorContainer = Danger, scrim = Scrim,
        inverseSurface = Ink, inverseOnSurface = Sand, inversePrimary = MossSoft,
    )

@Composable
fun PebbleComponentTheme(cjk: FontFamily = PebbleWenKai, dark: Boolean = androidx.compose.foundation.isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val typography = remember(cjk) {
        fun type(size: Int, leading: Int, weight: FontWeight = FontWeight.Normal) =
            TextStyle(fontFamily = cjk, fontSize = size.sp, lineHeight = leading.sp,
                fontWeight = weight, fontSynthesis = FontSynthesis.None)
        val medium = FontWeight.Medium
        Typography(
            displayLarge = type(48,58,medium), displayMedium = type(32,42,medium), displaySmall = type(24,34,medium),
            headlineLarge = type(32,42,medium), headlineMedium = type(24,34,medium), headlineSmall = type(20,30,medium),
            titleLarge = type(24,34,medium), titleMedium = type(20,30,medium), titleSmall = type(18,28,medium),
            bodyLarge = type(16,26), bodyMedium = type(14,20), bodySmall = type(12,18),
            labelLarge = type(16,26,medium), labelMedium = type(14,20,medium), labelSmall = type(12,18),
        )
    }
    val palette = if (dark) nightPalette else dayPalette
    val colors = remember(palette) { palette.materialColors() }
    val selection = remember(palette) { TextSelectionColors(palette.Moss, palette.Moss.copy(alpha = .25f)) }
    MaterialTheme(colorScheme = colors, typography = typography) {
        CompositionLocalProvider(LocalPebblePalette provides palette, LocalContentColor provides palette.Ink, LocalTextSelectionColors provides selection) {
            ProvideTextStyle(typography.bodyLarge, content)
        }
    }
}

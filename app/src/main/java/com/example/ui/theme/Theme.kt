package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

@Immutable
data class AegisExtendedColors(
    val cyanAccent: Color = LuminousCyan,
    val violetAccent: Color = CyberViolet,
    val emerald: Color = ShieldEmerald,
    val emeraldContainer: Color = ShieldEmeraldContainer,
    val amber: Color = WarningAmber,
    val amberContainer: Color = WarningAmberContainer,
    val crimson: Color = EmergencyCrimson,
    val crimsonContainer: Color = EmergencyCrimsonContainer,
    val cardBorder: Color = HairlineBorder,
    val elevatedCard: Color = ElevatedNavy
)

val LocalAegisColors = staticCompositionLocalOf { AegisExtendedColors() }

private val AegisDarkColorScheme = darkColorScheme(
    primary = ElectricCobalt,
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF172B4D),
    onPrimaryContainer = CobaltBright,
    secondary = CyberViolet,
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFF271B47),
    onSecondaryContainer = SoftLavender,
    tertiary = LuminousCyan,
    onTertiary = ObsidianVoid,
    tertiaryContainer = Color(0xFF0E2A3A),
    onTertiaryContainer = LuminousCyan,
    background = ObsidianVoid,
    onBackground = InkPrimary,
    surface = MidnightSlate,
    onSurface = InkPrimary,
    surfaceVariant = FrostedNavy,
    onSurfaceVariant = InkSecondary,
    surfaceContainerLowest = ObsidianVoid,
    surfaceContainerLow = MidnightSlate,
    surfaceContainer = FrostedNavy,
    surfaceContainerHigh = ElevatedNavy,
    surfaceContainerHighest = Color(0xFF232E47),
    outline = HairlineBorder,
    outlineVariant = Color(0xFF1D2740),
    error = EmergencyCrimson,
    onError = Color(0xFFFFFFFF),
    errorContainer = EmergencyCrimsonContainer,
    onErrorContainer = Color(0xFFFCA5A5)
)

private val AegisShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(32.dp)
)

@Composable
fun AegisVoiceTheme(
    content: @Composable () -> Unit
) {
    val extended = AegisExtendedColors()
    CompositionLocalProvider(LocalAegisColors provides extended) {
        MaterialTheme(
            colorScheme = AegisDarkColorScheme,
            typography = AegisTypography,
            shapes = AegisShapes,
            content = content
        )
    }
}

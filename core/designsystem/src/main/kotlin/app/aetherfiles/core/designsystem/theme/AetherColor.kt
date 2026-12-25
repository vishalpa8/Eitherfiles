package app.aetherfiles.core.designsystem.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/**
 * Aether Warm Graphite colour tokens.
 * Deliberately avoids pure white, pure black, heavy gradients, or garish accents.
 */
@Immutable
data class AetherPalette(
    val canvas: Color = Color(0xFFD9DCD6),
    val surfacePrimary: Color = Color(0xFFE7E9E3),
    val surfaceSecondary: Color = Color(0xFFCED3CC),
    val surfaceElevated: Color = Color(0xFFECEDE8),
    val inkPrimary: Color = Color(0xFF252D29),
    val inkSecondary: Color = Color(0xFF56605A),
    val inkMuted: Color = Color(0xFF68716B),
    val accent: Color = Color(0xFF396D63),
    val accentPressed: Color = Color(0xFF2E5951),
    val accentOn: Color = Color(0xFFF3F5F1),
    val accentSubtle: Color = Color(0xFFD0DDD7),
    val warmAccent: Color = Color(0xFFB58A54),
    val warmSubtle: Color = Color(0xFFE5DACB),
    val destructive: Color = Color(0xFFB85D57),
    val destructiveOn: Color = Color(0xFFF8F4F3),
    val destructiveSubtle: Color = Color(0xFFE7D5D2),
    val border: Color = Color(0xFFBFC6BE),
    val borderSubtle: Color = Color(0xFFCCD2CA),
)

val LocalAetherPalette = staticCompositionLocalOf { AetherPalette() }

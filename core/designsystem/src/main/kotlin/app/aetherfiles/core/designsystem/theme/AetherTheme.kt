package app.aetherfiles.core.designsystem.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable

private fun AetherPalette.toMaterialColorScheme() = lightColorScheme(
    primary = accent,
    onPrimary = accentOn,
    primaryContainer = accentSubtle,
    onPrimaryContainer = inkPrimary,
    secondary = warmAccent,
    onSecondary = accentOn,
    secondaryContainer = warmSubtle,
    onSecondaryContainer = inkPrimary,
    tertiary = accentPressed,
    onTertiary = accentOn,
    background = canvas,
    onBackground = inkPrimary,
    surface = surfacePrimary,
    onSurface = inkPrimary,
    surfaceVariant = surfaceSecondary,
    onSurfaceVariant = inkSecondary,
    surfaceContainerLowest = surfaceElevated,
    surfaceContainerLow = surfacePrimary,
    surfaceContainer = surfacePrimary,
    surfaceContainerHigh = surfaceSecondary,
    surfaceContainerHighest = surfaceSecondary,
    outline = border,
    outlineVariant = borderSubtle,
    error = destructive,
    onError = destructiveOn,
    errorContainer = destructiveSubtle,
    onErrorContainer = inkPrimary,
)

@Composable
fun AetherTheme(
    palette: AetherPalette = AetherPalette(),
    content: @Composable () -> Unit,
) {
    CompositionLocalProvider(LocalAetherPalette provides palette) {
        MaterialTheme(
            colorScheme = palette.toMaterialColorScheme(),
            typography = AetherTypography,
            shapes = AetherShapes,
            content = content,
        )
    }
}

object AetherTheme {
    val palette: AetherPalette
        @Composable
        @ReadOnlyComposable
        get() = LocalAetherPalette.current
}

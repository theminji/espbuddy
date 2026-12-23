package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.dp

private val BotBridgeDarkColorScheme = darkColorScheme(
    primary = AccentPrimary,
    onPrimary = OnAccentPrimary,
    primaryContainer = AccentContainer,
    onPrimaryContainer = OnAccentContainer,
    secondary = SignalAmber,
    onSecondary = BgCanvas,
    secondaryContainer = SignalAmberContainer,
    onSecondaryContainer = SignalAmber,
    tertiary = SignalBlue,
    onTertiary = BgCanvas,
    tertiaryContainer = SignalBlueContainer,
    onTertiaryContainer = SignalBlue,
    background = BgCanvas,
    onBackground = TextPrimary,
    surface = SurfaceBase,
    onSurface = TextPrimary,
    surfaceVariant = SurfaceCard,
    onSurfaceVariant = TextSecondary,
    surfaceContainerLowest = BgCanvas,
    surfaceContainerLow = SurfaceBase,
    surfaceContainer = SurfaceCard,
    surfaceContainerHigh = SurfaceElevated,
    surfaceContainerHighest = SurfaceHighest,
    outline = Hairline,
    outlineVariant = HairlineSubtle,
    error = StatusError,
    onError = BgCanvas,
    errorContainer = StatusErrorContainer,
    onErrorContainer = OnStatusErrorContainer
)

val BotBridgeShapes = Shapes(
    extraSmall = RoundedCornerShape(4.dp),
    small = RoundedCornerShape(6.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(14.dp),
    extraLarge = RoundedCornerShape(18.dp)
)

@Composable
fun BotBridgeTheme(
    content: @Composable () -> Unit
) {
    MaterialTheme(
        colorScheme = BotBridgeDarkColorScheme,
        typography = BotBridgeTypography,
        shapes = BotBridgeShapes,
        content = content
    )
}

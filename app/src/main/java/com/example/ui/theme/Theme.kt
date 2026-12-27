package com.example.ui.theme

import android.os.Build
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

@Immutable
data class SemanticColors(
    val green: Color,
    val greenContainer: Color,
    val amber: Color,
    val amberContainer: Color,
    val blue: Color,
    val blueContainer: Color,
    val danger: Color
)

private val DarkSemanticColors = SemanticColors(
    green = SignalGreenDark,
    greenContainer = SignalGreenContainerDark,
    amber = SignalAmberDark,
    amberContainer = SignalAmberContainerDark,
    blue = SignalBlueDark,
    blueContainer = SignalBlueContainerDark,
    danger = StatusErrorDark
)

private val LightSemanticColors = SemanticColors(
    green = SignalGreenLight,
    greenContainer = SignalGreenContainerLight,
    amber = SignalAmberLight,
    amberContainer = SignalAmberContainerLight,
    blue = SignalBlueLight,
    blueContainer = SignalBlueContainerLight,
    danger = StatusErrorLight
)

val LocalSemanticColors = staticCompositionLocalOf { DarkSemanticColors }

object BotBridgeThemeTokens {
    val semantic: SemanticColors
        @Composable
        @ReadOnlyComposable
        get() = LocalSemanticColors.current
}

// Expressive spring physics motion system (M3E style spatial + effects springs)
object M3EMotion {
    fun <T> spatialSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioMediumBouncy,
        stiffness = Spring.StiffnessMediumLow
    )

    fun <T> gentleSpatialSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioLowBouncy,
        stiffness = Spring.StiffnessLow
    )

    fun <T> effectsSpring() = spring<T>(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium
    )
}

private val BotBridgeDarkColorScheme = darkColorScheme(
    primary = M3EDarkPrimary,
    onPrimary = M3EDarkOnPrimary,
    primaryContainer = M3EDarkPrimaryContainer,
    onPrimaryContainer = M3EDarkOnPrimaryContainer,
    secondary = M3EDarkSecondary,
    onSecondary = M3EDarkOnSecondary,
    secondaryContainer = M3EDarkSecondaryContainer,
    onSecondaryContainer = M3EDarkOnSecondaryContainer,
    tertiary = M3EDarkTertiary,
    onTertiary = M3EDarkOnTertiary,
    tertiaryContainer = M3EDarkTertiaryContainer,
    onTertiaryContainer = M3EDarkOnTertiaryContainer,
    background = M3EDarkBackground,
    onBackground = M3EDarkOnBackground,
    surface = M3EDarkSurface,
    onSurface = M3EDarkOnSurface,
    surfaceVariant = M3EDarkSurfaceVariant,
    onSurfaceVariant = M3EDarkOnSurfaceVariant,
    surfaceContainerLowest = M3EDarkSurfaceContainerLowest,
    surfaceContainerLow = M3EDarkSurfaceContainerLow,
    surfaceContainer = M3EDarkSurfaceContainer,
    surfaceContainerHigh = M3EDarkSurfaceContainerHigh,
    surfaceContainerHighest = M3EDarkSurfaceContainerHighest,
    outline = M3EDarkOutline,
    outlineVariant = M3EDarkOutlineVariant,
    error = M3EDarkError,
    onError = M3EDarkOnError,
    errorContainer = M3EDarkErrorContainer,
    onErrorContainer = M3EDarkOnErrorContainer
)

private val BotBridgeLightColorScheme = lightColorScheme(
    primary = M3ELightPrimary,
    onPrimary = M3ELightOnPrimary,
    primaryContainer = M3ELightPrimaryContainer,
    onPrimaryContainer = M3ELightOnPrimaryContainer,
    secondary = M3ELightSecondary,
    onSecondary = M3ELightOnSecondary,
    secondaryContainer = M3ELightSecondaryContainer,
    onSecondaryContainer = M3ELightOnSecondaryContainer,
    tertiary = M3ELightTertiary,
    onTertiary = M3ELightOnTertiary,
    tertiaryContainer = M3ELightTertiaryContainer,
    onTertiaryContainer = M3ELightOnTertiaryContainer,
    background = M3ELightBackground,
    onBackground = M3ELightOnBackground,
    surface = M3ELightSurface,
    onSurface = M3ELightOnSurface,
    surfaceVariant = M3ELightSurfaceVariant,
    onSurfaceVariant = M3ELightOnSurfaceVariant,
    surfaceContainerLowest = M3ELightSurfaceContainerLowest,
    surfaceContainerLow = M3ELightSurfaceContainerLow,
    surfaceContainer = M3ELightSurfaceContainer,
    surfaceContainerHigh = M3ELightSurfaceContainerHigh,
    surfaceContainerHighest = M3ELightSurfaceContainerHighest,
    outline = M3ELightOutline,
    outlineVariant = M3ELightOutlineVariant,
    error = M3ELightError,
    onError = M3ELightOnError,
    errorContainer = M3ELightErrorContainer,
    onErrorContainer = M3ELightOnErrorContainer
)

// High-contrast varied M3E shape scale: generous soft cards contrasted with crisp small corners & pills
val BotBridgeShapes = Shapes(
    extraSmall = RoundedCornerShape(10.dp),
    small = RoundedCornerShape(16.dp),
    medium = RoundedCornerShape(24.dp),
    large = RoundedCornerShape(28.dp),
    extraLarge = RoundedCornerShape(36.dp)
)

@Composable
fun BotBridgeTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit
) {
    val context = LocalContext.current
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> BotBridgeDarkColorScheme
        else -> BotBridgeLightColorScheme
    }
    val semantics = if (darkTheme) DarkSemanticColors else LightSemanticColors

    CompositionLocalProvider(LocalSemanticColors provides semantics) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = BotBridgeTypography,
            shapes = BotBridgeShapes,
            content = content
        )
    }
}

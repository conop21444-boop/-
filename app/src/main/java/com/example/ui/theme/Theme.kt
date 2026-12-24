package com.example.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

private val SaydLightColors = lightColorScheme(
    primary = HunterGreenPrimary,
    onPrimary = Color.White,
    primaryContainer = HunterGreenContainer,
    onPrimaryContainer = OnHunterGreenContainer,
    secondary = SkyBlueSecondary,
    onSecondary = Color.White,
    secondaryContainer = SkyBlueContainer,
    onSecondaryContainer = OnSkyBlueContainer,
    tertiary = TargetOrangeTertiary,
    onTertiary = Color.White,
    tertiaryContainer = TargetOrangeContainer,
    onTertiaryContainer = OnTargetOrangeContainer,
    background = ClayBackground,
    onBackground = ClayOnSurface,
    surface = ClaySurface,
    onSurface = ClayOnSurface,
    surfaceVariant = ClaySurfaceContainer,
    onSurfaceVariant = ClayOnSurfaceVariant,
    surfaceContainerLowest = ClaySurfaceLowest,
    surfaceContainerLow = ClaySurfaceLow,
    surfaceContainer = ClaySurfaceContainer,
    surfaceContainerHigh = ClaySurfaceHigh,
    outline = ClayOutline,
    outlineVariant = ClayOutlineVariant,
    error = ErrorRedLight,
    onError = Color.White,
    errorContainer = ErrorContainerLight,
    onErrorContainer = OnErrorContainerLight
)

private val SaydDarkColors = darkColorScheme(
    primary = NightHunterGreen,
    onPrimary = NightOnHunterGreen,
    primaryContainer = NightHunterGreenContainer,
    onPrimaryContainer = NightOnHunterGreenContainer,
    secondary = NightSkyBlue,
    onSecondary = NightOnSkyBlue,
    secondaryContainer = NightSkyBlueContainer,
    onSecondaryContainer = NightOnSkyBlueContainer,
    tertiary = NightTargetOrange,
    onTertiary = NightOnTargetOrange,
    tertiaryContainer = NightTargetOrangeContainer,
    onTertiaryContainer = NightOnTargetOrangeContainer,
    background = NightBackground,
    onBackground = NightOnSurface,
    surface = NightSurface,
    onSurface = NightOnSurface,
    surfaceVariant = NightSurfaceContainer,
    onSurfaceVariant = NightOnSurfaceVariant,
    surfaceContainerLowest = NightSurfaceLowest,
    surfaceContainerLow = NightSurfaceLow,
    surfaceContainer = NightSurfaceContainer,
    surfaceContainerHigh = NightSurfaceHigh,
    outline = NightOutline,
    outlineVariant = NightOutlineVariant,
    error = ErrorRedDark,
    onError = Color(0xFF690005),
    errorContainer = ErrorContainerDark,
    onErrorContainer = OnErrorContainerDark
)

val SaydShapes = Shapes(
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(30.dp)
)

@Composable
fun SaydTheme(
    themeMode: String = "system",
    content: @Composable () -> Unit
) {
    val darkTheme = when (themeMode) {
        "dark" -> true
        "light" -> false
        else -> isSystemInDarkTheme()
    }
    val colorScheme = if (darkTheme) SaydDarkColors else SaydLightColors

    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = SaydShapes,
            content = content
        )
    }
}

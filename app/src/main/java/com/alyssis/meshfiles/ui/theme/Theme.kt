package com.alyssis.meshfiles.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

private val MeshDarkColorScheme = darkColorScheme(
    primary = MeshDarkPrimary,
    onPrimary = MeshDarkOnPrimary,
    primaryContainer = MeshDarkContainer,
    onPrimaryContainer = MeshDarkOnContainer,
    secondary = MeshDarkSecondary,
    secondaryContainer = MeshDarkSecondaryContainer,
    onSecondaryContainer = MeshDarkSecondaryOnContainer,
    tertiary = MeshDarkPrimary,
    background = MeshDarkSurface,
    surface = MeshDarkSurface,
    surfaceContainer = MeshDarkSurfaceContainer,
    surfaceContainerHigh = MeshDarkSurfaceContainerHigh,
)

private val MeshLightColorScheme = lightColorScheme(
    primary = MeshTealPrimary,
    onPrimary = MeshTealOnPrimary,
    primaryContainer = MeshTealContainer,
    onPrimaryContainer = MeshTealOnContainer,
    secondary = MeshSlateSecondary,
    secondaryContainer = MeshSlateContainer,
    onSecondaryContainer = MeshSlateOnContainer,
    tertiary = MeshCyanTertiary,
    tertiaryContainer = MeshCyanContainer,
    onTertiaryContainer = MeshCyanOnContainer,
    background = MeshLightSurface,
    surface = MeshLightSurface,
    surfaceContainer = MeshLightSurfaceContainer,
    surfaceContainerHigh = MeshLightSurfaceContainerHigh,
)

@Composable
fun MeshFilesTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> MeshDarkColorScheme
        else -> MeshLightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content,
    )
}

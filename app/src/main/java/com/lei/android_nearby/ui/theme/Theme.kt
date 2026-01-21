package com.lei.android_nearby.ui.theme

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

private val DarkColorScheme = darkColorScheme(
    primary = Teal500,
    onPrimary = White,
    secondary = Navy800,
    onSecondary = White,
    tertiary = Gold500,
    background = Color(0xFF0B1420),
    onBackground = Color(0xFFE7EDF3),
    surface = Color(0xFF132030),
    onSurface = Color(0xFFE7EDF3),
    surfaceVariant = Color(0xFF1B2A3A),
    onSurfaceVariant = Color(0xFFB3C0CB),
    outline = Color(0xFF2C3B4D),
    inverseSurface = White,
    inverseOnSurface = Navy900
)

private val LightColorScheme = lightColorScheme(
    primary = Teal600,
    onPrimary = White,
    secondary = Navy800,
    onSecondary = White,
    tertiary = Gold500,
    background = Mist50,
    onBackground = Navy900,
    surface = White,
    onSurface = Navy900,
    surfaceVariant = Color(0xFFF0F3F6),
    onSurfaceVariant = Slate600,
    outline = Slate200,
    inverseSurface = Navy900,
    inverseOnSurface = White
)

@Composable
fun Android_nearbyTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    // Dynamic color is available on Android 12+
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val context = LocalContext.current
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> DarkColorScheme
        else -> LightColorScheme
    }

    MaterialTheme(
        colorScheme = colorScheme,
        typography = Typography,
        content = content
    )
}

package com.jarvis.assistant.ui.theme

import android.app.Activity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme

data class JarvisColors(
    val background: Color,
    val primary: Color,
    val secondary: Color,
    val divider: Color,
    val isDark: Boolean
)

private val DarkPalette = JarvisColors(
    background = Color(0xFF000000),
    primary = Color(0xFFFFFFFF),
    secondary = Color(0xFF808080),
    divider = Color(0xFF262626),
    isDark = true
)

private val LightPalette = JarvisColors(
    background = Color(0xFFFFFFFF),
    primary = Color(0xFF000000),
    secondary = Color(0xFF808080),
    divider = Color(0xFFD9D9D9),
    isDark = false
)

val LocalJarvisColors = staticCompositionLocalOf { DarkPalette }

val StatusMonoStyle = TextStyle(
    fontFamily = FontFamily.Monospace,
    fontWeight = FontWeight.Normal,
    fontSize = 12.sp,
    letterSpacing = 2.4.sp
)

private val JarvisTypography = Typography(
    bodyLarge = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Light,
        fontSize = 16.sp,
        lineHeight = 22.sp
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Light,
        fontSize = 14.sp,
        lineHeight = 20.sp
    ),
    labelMedium = StatusMonoStyle
)

object JarvisTheme {
    val colors: JarvisColors
        @Composable get() = LocalJarvisColors.current
}

@Composable
fun JarvisTheme(
    isDark: Boolean,
    content: @Composable () -> Unit
) {
    val palette = if (isDark) DarkPalette else LightPalette
    val m3Colors = if (isDark) {
        darkColorScheme(
            background = palette.background,
            surface = palette.background,
            onBackground = palette.primary,
            onSurface = palette.primary,
            primary = palette.primary,
            onPrimary = palette.background,
            secondary = palette.secondary,
            outline = palette.divider
        )
    } else {
        lightColorScheme(
            background = palette.background,
            surface = palette.background,
            onBackground = palette.primary,
            onSurface = palette.primary,
            primary = palette.primary,
            onPrimary = palette.background,
            secondary = palette.secondary,
            outline = palette.divider
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            insetsController.isAppearanceLightStatusBars = !isDark
            insetsController.isAppearanceLightNavigationBars = !isDark
        }
    }

    CompositionLocalProvider(LocalJarvisColors provides palette) {
        MaterialTheme(
            colorScheme = m3Colors,
            typography = JarvisTypography,
            content = content
        )
    }
}

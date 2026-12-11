package com.emmaneyboy.nzdnstt

import android.os.Build
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

internal enum class AppThemeMode(val preferenceValue: String, val label: String) {
    SYSTEM("system", "System default"),
    LIGHT("light", "Light"),
    DARK("dark", "Dark")
}

private val LightColors = lightColorScheme(
    primary = Color(0xFF006B59),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFA0F2D9),
    onPrimaryContainer = Color(0xFF002019),
    secondary = Color(0xFF4B635B),
    secondaryContainer = Color(0xFFCDE9DD),
    onSecondaryContainer = Color(0xFF092019),
    tertiary = Color(0xFF5A5F98),
    background = Color(0xFFF6FAF7),
    surface = Color(0xFFF6FAF7)
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF81D6BE),
    onPrimary = Color(0xFF00382E),
    primaryContainer = Color(0xFF005142),
    onPrimaryContainer = Color(0xFFA0F2D9),
    secondary = Color(0xFFB1CCC1),
    secondaryContainer = Color(0xFF344B43),
    onSecondaryContainer = Color(0xFFCDE9DD),
    tertiary = Color(0xFFC2C5FF),
    background = Color(0xFF101512),
    surface = Color(0xFF101512)
)

@Composable
internal fun NzdnsttTheme(dark: Boolean, content: @Composable () -> Unit) {
    val context = LocalContext.current
    val colors = if (Build.VERSION.SDK_INT >= 31) {
        if (dark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (dark) DarkColors else LightColors
    MaterialTheme(colorScheme = colors, content = content)
}

package com.novogence.novotunes.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val NovoBlue = Color(0xFF1877F2)
private val NovoSkyBlue = Color(0xFF38B6FF)
private val NovoIndigo = Color(0xFF6E48F5)
private val NovoTeal = Color(0xFF0EA5E9)

private val LightColorScheme = lightColorScheme(
    primary = NovoBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBEAFE),
    onPrimaryContainer = Color(0xFF0E3A8A),
    secondary = NovoIndigo,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFEDE9FE),
    onSecondaryContainer = Color(0xFF3B1F99),
    tertiary = NovoTeal,
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFE0F2FE),
    onTertiaryContainer = Color(0xFF075985),
    background = Color(0xFFF8FAFC),
    onBackground = Color(0xFF0F172A),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF0F172A),
    surfaceVariant = Color(0xFFF1F5F9),
    onSurfaceVariant = Color(0xFF475569),
    outline = Color(0xFFCBD5E1),
    outlineVariant = Color(0xFFE2E8F0)
)

private val DarkColorScheme = darkColorScheme(
    primary = NovoSkyBlue,
    onPrimary = Color(0xFF052447),
    primaryContainer = Color(0xFF134896),
    onPrimaryContainer = Color(0xFFD8ECFF),
    secondary = Color(0xFFA78BFA),
    onSecondary = Color(0xFF281263),
    secondaryContainer = Color(0xFF4628A8),
    onSecondaryContainer = Color(0xFFEDE9FE),
    tertiary = Color(0xFF38BDF8),
    onTertiary = Color(0xFF062C43),
    tertiaryContainer = Color(0xFF0C4A6E),
    onTertiaryContainer = Color(0xFFE0F2FE),
    background = Color(0xFF0D1117),
    onBackground = Color(0xFFF1F5F9),
    surface = Color(0xFF141A24),
    onSurface = Color(0xFFF1F5F9),
    surfaceVariant = Color(0xFF1E2635),
    onSurfaceVariant = Color(0xFF94A3B8),
    outline = Color(0xFF334155),
    outlineVariant = Color(0xFF232C3D)
)

@Composable
fun NovoTunesTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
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
        content = content
    )
}

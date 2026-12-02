package com.novogence.lmstudioclient.ui.theme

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

val StatusLoadedGreen = Color(0xFF2E7D32)
val StatusLoadedGreenContainer = Color(0xFFE8F5E9)
val StatusIdleAmber = Color(0xFFEF6C00)
val DefaultStarGold = Color(0xFFF9A825)

private val DarkColorScheme = darkColorScheme(
    primary = Color(0xFFB4C5FF),
    onPrimary = Color(0xFF002A78),
    primaryContainer = Color(0xFF1F3F8F),
    onPrimaryContainer = Color(0xFFDBE1FF),
    secondary = Color(0xFFC1C6DD),
    secondaryContainer = Color(0xFF414659),
    tertiary = Color(0xFF81C784),
    surface = Color(0xFF121318),
    surfaceVariant = Color(0xFF222530)
)

private val LightColorScheme = lightColorScheme(
    primary = Color(0xFF3955B4),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFDBE1FF),
    onPrimaryContainer = Color(0xFF00174D),
    secondary = Color(0xFF585E72),
    secondaryContainer = Color(0xFFDDE2F9),
    tertiary = Color(0xFF2E7D32),
    surface = Color(0xFFFBFBFF),
    surfaceVariant = Color(0xFFEAEBF4)
)

@Composable
fun LMStudioClientTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    dynamicColor: Boolean = true,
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

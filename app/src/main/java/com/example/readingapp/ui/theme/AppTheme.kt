package com.example.readingapp.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

private val Ink = Color(0xFF101318)
private val SurfaceInk = Color(0xFF1A1F26)
private val Ivory = Color(0xFFF1EBDD)
private val Gold = Color(0xFFE6B96A)

@Composable
fun AppTheme(theme: String, highContrast: Boolean, content: @Composable () -> Unit) {
    val dark = theme == "dark" || theme == "amoled" || (theme == "system" && isSystemInDarkTheme())
    val background = when {
        theme == "amoled" -> Color.Black
        highContrast && dark -> Color.Black
        else -> Ink
    }
    val foreground = if (highContrast) Color.White else Ivory
    MaterialTheme(
        colorScheme = if (dark) darkColorScheme(
            background = background,
            surface = if (theme == "amoled") Color(0xFF080808) else SurfaceInk,
            primary = Gold,
            onBackground = foreground,
            onSurface = foreground,
            onPrimary = Ink
        ) else lightColorScheme(
            primary = Color(0xFF684500), background = Color(0xFFFFFBF4), surface = Color.White,
            onBackground = Color(0xFF1C1B18), onSurface = Color(0xFF1C1B18)
        ),
        content = content
    )
}

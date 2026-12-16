package com.example.readingapp.ui.theme

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

private val Ink = Color(0xFF101318)
private val SurfaceInk = Color(0xFF1A1F26)
private val SurfaceVariantInk = Color(0xFF232A34)
private val Ivory = Color(0xFFF1EBDD)
private val MutedIvory = Color(0xFFC4BDB0)
private val Gold = Color(0xFFE6B96A)
private val GoldContainerDark = Color(0xFF3E3016)
private val OutlineDark = Color(0xFF424A56)

private val WarmPaper = Color(0xFFFFFBF4)
private val WarmSurfaceVariant = Color(0xFFF2EADF)
private val Espresso = Color(0xFF1C1B18)
private val MutedEspresso = Color(0xFF534E45)
private val WarmAmber = Color(0xFF684500)
private val WarmAmberContainer = Color(0xFFF5DFB8)
private val OutlineLight = Color(0xFFC8BEB0)

@Composable
fun AppTheme(theme: String, highContrast: Boolean, content: @Composable () -> Unit) {
    val dark = theme == "dark" || theme == "amoled" || (theme == "system" && isSystemInDarkTheme())
    val background = when {
        theme == "amoled" -> Color.Black
        highContrast && dark -> Color.Black
        else -> Ink
    }
    val surface = when {
        theme == "amoled" -> Color(0xFF0A0C0F)
        highContrast && dark -> Color(0xFF0E1116)
        else -> SurfaceInk
    }
    val surfaceVariant = when {
        theme == "amoled" -> Color(0xFF151920)
        else -> SurfaceVariantInk
    }
    val foreground = if (highContrast) Color.White else Ivory
    val mutedForeground = if (highContrast) Color(0xFFE5E1D8) else MutedIvory

    val colorScheme = if (dark) {
        darkColorScheme(
            primary = Gold,
            onPrimary = Ink,
            primaryContainer = GoldContainerDark,
            onPrimaryContainer = Ivory,
            secondary = Gold,
            onSecondary = Ink,
            secondaryContainer = GoldContainerDark,
            onSecondaryContainer = Ivory,
            background = background,
            onBackground = foreground,
            surface = surface,
            onSurface = foreground,
            surfaceVariant = surfaceVariant,
            onSurfaceVariant = mutedForeground,
            outline = OutlineDark,
            outlineVariant = Color(0xFF2E3540),
            surfaceContainerLowest = background,
            surfaceContainerLow = surface,
            surfaceContainer = surface,
            surfaceContainerHigh = surfaceVariant,
            surfaceContainerHighest = Color(0xFF2D3542),
        )
    } else {
        lightColorScheme(
            primary = WarmAmber,
            onPrimary = Color.White,
            primaryContainer = WarmAmberContainer,
            onPrimaryContainer = Espresso,
            secondary = WarmAmber,
            onSecondary = Color.White,
            secondaryContainer = WarmAmberContainer,
            onSecondaryContainer = Espresso,
            background = WarmPaper,
            onBackground = if (highContrast) Color.Black else Espresso,
            surface = Color.White,
            onSurface = if (highContrast) Color.Black else Espresso,
            surfaceVariant = WarmSurfaceVariant,
            onSurfaceVariant = if (highContrast) Espresso else MutedEspresso,
            outline = OutlineLight,
            outlineVariant = Color(0xFFE2D8C8),
            surfaceContainerLowest = Color.White,
            surfaceContainerLow = WarmPaper,
            surfaceContainer = WarmSurfaceVariant,
            surfaceContainerHigh = Color(0xFFECE2D4),
            surfaceContainerHighest = Color(0xFFE4D8C7),
        )
    }

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = !dark
            controller.isAppearanceLightNavigationBars = !dark
        }
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}

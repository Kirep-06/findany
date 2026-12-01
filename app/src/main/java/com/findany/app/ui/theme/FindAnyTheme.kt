package com.findany.app.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val skyBlue = Color(0xFF007AFF)

private val lightColors = lightColorScheme(
    primary = skyBlue,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE3F0FF),
    onPrimaryContainer = Color(0xFF005EC4),
    background = Color(0xFFF2F4F7),
    onBackground = Color(0xFF14181F),
    surface = Color.White,
    onSurface = Color(0xFF14181F),
    surfaceVariant = Color(0xFFF3F5F8),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFECEFF4),
    surfaceContainer = Color(0xFFF3F5F8),
    surfaceContainerHigh = Color(0xFFECEFF4),
    surfaceContainerHighest = Color(0xFFE8ECF2),
    onSurfaceVariant = Color(0xFF6B7280),
    outline = Color(0xFF7A8390),
    outlineVariant = Color(0xFFE8ECF2),
    secondaryContainer = Color(0xFFE3F0FF),
    onSecondaryContainer = Color(0xFF005EC4),
    errorContainer = Color(0xFFFFE5E3),
    onErrorContainer = Color(0xFF84271F),
)

private val darkColors = darkColorScheme(
    primary = Color(0xFF2E8CFF),
    onPrimary = Color(0xFF0F1115),
    primaryContainer = Color(0xFF173254),
    onPrimaryContainer = Color(0xFFA8D1FF),
    background = Color(0xFF0F1115),
    onBackground = Color(0xFFF3F4F6),
    surface = Color(0xFF1A1D24),
    onSurface = Color(0xFFF3F4F6),
    surfaceVariant = Color(0xFF232730),
    surfaceContainerLowest = Color(0xFF1A1D24),
    surfaceContainerLow = Color(0xFF252A34),
    surfaceContainer = Color(0xFF232730),
    surfaceContainerHigh = Color(0xFF252A34),
    surfaceContainerHighest = Color(0xFF2A2F3A),
    onSurfaceVariant = Color(0xFF9CA3AF),
    outline = Color(0xFF777F8E),
    outlineVariant = Color(0xFF2A2F3A),
    secondaryContainer = Color(0xFF173254),
    onSecondaryContainer = Color(0xFFA8D1FF),
    errorContainer = Color(0xFF462B2B),
    onErrorContainer = Color(0xFFFFBAB1),
)

private val cardShapes = Shapes(
    medium = RoundedCornerShape(16.dp),
    large = RoundedCornerShape(24.dp),
    extraLarge = RoundedCornerShape(28.dp),
)

internal data class IndexBadgeColors(val container: Color, val content: Color, val dot: Color)

private val lightReady = IndexBadgeColors(Color(0xFFD7F5DF), Color(0xFF164F2B), Color(0xFF278046))
private val darkReady = IndexBadgeColors(Color(0xFF203D2B), Color(0xFFB7E8C2), Color(0xFF77D391))
internal val LocalIndexReadyColors = staticCompositionLocalOf { lightReady }

@Composable
internal fun FindAnyTheme(content: @Composable () -> Unit) {
    val dark = isSystemInDarkTheme()
    CompositionLocalProvider(LocalIndexReadyColors provides if (dark) darkReady else lightReady) {
        MaterialTheme(
            colorScheme = if (dark) darkColors else lightColors,
            shapes = cardShapes,
            content = content,
        )
    }
}

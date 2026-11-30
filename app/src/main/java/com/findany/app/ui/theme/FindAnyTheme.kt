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
    onPrimary = Color(0xFF061423),
    primaryContainer = Color(0xFFDFEDFF),
    onPrimaryContainer = Color(0xFF064584),
    background = Color(0xFFF3F5F8),
    onBackground = Color(0xFF151C26),
    surface = Color.White,
    onSurface = Color(0xFF151C26),
    surfaceVariant = Color(0xFFEFF2F6),
    onSurfaceVariant = Color(0xFF4F5D6E),
    outlineVariant = Color(0xFFEFF2F6),
    errorContainer = Color(0xFFFFE5E3),
    onErrorContainer = Color(0xFF84271F),
)

private val darkColors = darkColorScheme(
    primary = skyBlue,
    onPrimary = Color(0xFF061423),
    primaryContainer = Color(0xFF253B56),
    onPrimaryContainer = Color(0xFFBBD8FF),
    background = Color(0xFF16181D),
    onBackground = Color(0xFFF0F3F8),
    surface = Color(0xFF20232A),
    onSurface = Color(0xFFF0F3F8),
    surfaceVariant = Color(0xFF2A2E36),
    onSurfaceVariant = Color(0xFFB5C0D0),
    outlineVariant = Color(0xFF30353D),
    errorContainer = Color(0xFF462B2B),
    onErrorContainer = Color(0xFFFFBAB1),
)

private val cardShapes = Shapes(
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

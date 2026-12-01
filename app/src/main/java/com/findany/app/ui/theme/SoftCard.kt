package com.findany.app.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

private val softShadowColor = Color.Black.copy(alpha = 0.06f)

internal fun Modifier.softShadow(shape: Shape): Modifier = shadow(
    elevation = 2.dp,
    shape = shape,
    clip = false,
    ambientColor = softShadowColor,
    spotColor = softShadowColor,
)

@Composable
internal fun SoftCard(
    modifier: Modifier = Modifier,
    shape: Shape = MaterialTheme.shapes.large,
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier.softShadow(shape),
        color = MaterialTheme.colorScheme.surface,
        shape = shape,
        content = content,
    )
}

@Composable
internal fun SoftIconButton(onClick: () -> Unit, diameter: Dp = 44.dp, icon: @Composable () -> Unit) {
    IconButton(onClick = onClick, modifier = Modifier.size(48.dp)) {
        Box(
            Modifier.size(diameter).softShadow(CircleShape).background(MaterialTheme.colorScheme.surface, CircleShape),
            contentAlignment = Alignment.Center,
        ) { icon() }
    }
}

@Composable
internal fun InsetIcon(
    size: Dp = 36.dp,
    accented: Boolean = false,
    icon: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = Modifier.size(size),
        shape = RoundedCornerShape(12.dp),
        color = if (accented) colors.primaryContainer else colors.surfaceVariant,
        contentColor = if (accented) colors.onPrimaryContainer else colors.onSurfaceVariant,
    ) {
        Box(contentAlignment = Alignment.Center) { icon() }
    }
}

internal val SoftSheetShape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

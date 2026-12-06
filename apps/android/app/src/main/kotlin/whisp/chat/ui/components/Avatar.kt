package whisp.chat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import coil3.compose.AsyncImage
import kotlin.math.absoluteValue

/**
 * A person's picture, or their initial on a tonal container picked from their id so
 * each friend keeps the same color. Someone whose name is unknown (a group member
 * who is not your friend) gets a person glyph on a neutral tone, never "?".
 * Decorative: callers describe the person in text.
 */
@Composable
fun Avatar(
    name: String,
    id: String,
    imageUrl: String?,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    shape: Shape = CircleShape,
) {
    val initial = name.trim().firstOrNull()?.uppercase()
    val (container, content) = if (initial == null) {
        MaterialTheme.colorScheme.surfaceContainerHighest to MaterialTheme.colorScheme.onSurfaceVariant
    } else {
        avatarColors(id)
    }
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(container),
        contentAlignment = Alignment.Center,
    ) {
        if (initial == null) {
            Icon(Icons.Rounded.Person, contentDescription = null, tint = content, modifier = Modifier.size(size * 0.6f))
        } else {
            // Avatars never grow with font scale: the initial is part of the picture.
            val fontSize = with(LocalDensity.current) { (size * 0.4f).toSp() }
            Text(
                text = initial,
                color = content,
                fontWeight = FontWeight.SemiBold,
                fontSize = fontSize,
                lineHeight = fontSize,
            )
        }
        if (imageUrl != null) {
            AsyncImage(
                model = imageUrl,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size),
            )
        }
    }
}

@Composable
private fun avatarColors(id: String): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    // Strong tones so avatars stay visible on selected rows and chips, which use
    // the (primary-like) secondary container.
    val options = listOf(
        scheme.primary to scheme.onPrimary,
        scheme.tertiary to scheme.onTertiary,
        scheme.primaryContainer to scheme.onPrimaryContainer,
        scheme.tertiaryContainer to scheme.onTertiaryContainer,
    )
    return options[id.hashCode().absoluteValue % options.size]
}

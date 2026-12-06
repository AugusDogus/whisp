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
import androidx.compose.ui.graphics.luminance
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

/**
 * Idle faces stay out of whisp's meaning colors: never ember (unread photo) or
 * violet (unread video), and never the wallpaper's primary or tertiary, which
 * whisp's own scheme maps to exactly those. A neutral container plus four muted
 * hues (slate, sage, sand, mauve), each with a label at 4.5:1 or better.
 */
private data class AvatarTone(val light: Pair<Color, Color>, val dark: Pair<Color, Color>)

private val AvatarTones = listOf(
    AvatarTone(Color(0xFFD5DEE8) to Color(0xFF27323D), Color(0xFF39444F) to Color(0xFFD7E1EB)),
    AvatarTone(Color(0xFFD6E4D2) to Color(0xFF2A3A28), Color(0xFF384735) to Color(0xFFD8E7D4)),
    AvatarTone(Color(0xFFEBE1CC) to Color(0xFF453A22), Color(0xFF4A4231) to Color(0xFFEDE3CC)),
    AvatarTone(Color(0xFFE6D9E6) to Color(0xFF3F2E40), Color(0xFF46394A) to Color(0xFFEBDDEC)),
)

@Composable
private fun avatarColors(id: String): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    val slot = id.hashCode().absoluteValue % (AvatarTones.size + 1)
    if (slot == AvatarTones.size) return scheme.surfaceContainerHighest to scheme.onSurfaceVariant
    val dark = scheme.surface.luminance() < 0.5f
    val tone = AvatarTones[slot]
    return if (dark) tone.dark else tone.light
}

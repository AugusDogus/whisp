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
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInspectionMode
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.remember
import coil3.PlatformContext
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import kotlin.math.absoluteValue

/**
 * A person's picture, or their initial on a softly lit tone picked from their id
 * (spec 3.3), so each friend keeps the same color everywhere. Someone whose name
 * is unknown (a group member who is not your friend) gets a person glyph on a
 * neutral tone, never "?". Decorative: callers describe the person in text.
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
    val dark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Box(
        modifier = modifier
            .size(size)
            .clip(shape),
        contentAlignment = Alignment.Center,
    ) {
        if (initial == null) {
            Box(Modifier.size(size).background(MaterialTheme.colorScheme.surfaceContainerHighest), contentAlignment = Alignment.Center) {
                Icon(
                    Icons.Rounded.Person,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(size * 0.6f),
                )
            }
        } else {
            val tone = AvatarTone.of(id)
            val (top, bottom, label) = if (dark) tone.dark else tone.light
            Box(
                Modifier
                    .size(size)
                    .drawWithCache {
                        // Lit from the upper left, deeper at the lower right: a face, not a flat chip.
                        val linear = Brush.linearGradient(
                            listOf(top, bottom),
                            start = Offset.Zero,
                            end = Offset(this.size.width, this.size.height),
                        )
                        val radial = Brush.radialGradient(
                            listOf(Color.White.copy(alpha = if (dark) 0.10f else 0.35f), Color.Transparent),
                            center = Offset(this.size.width * 0.3f, this.size.height * 0.22f),
                            radius = this.size.minDimension * 0.6f,
                        )
                        onDrawBehind {
                            drawRect(linear)
                            drawRect(radial)
                        }
                    },
                contentAlignment = Alignment.Center,
            ) {
                // Avatars never grow with font scale: the initial is part of the picture.
                val fontSize = with(LocalDensity.current) { (size * 0.42f).toSp() }
                Text(
                    text = initial,
                    color = label,
                    fontWeight = FontWeight.Bold,
                    fontSize = fontSize,
                    lineHeight = fontSize,
                )
            }
        }
        // Screenshot tests have no network; the monogram is what they render.
        if (imageUrl != null && !LocalInspectionMode.current) {
            val context = LocalPlatformContext.current
            AsyncImage(
                model = remember(context, imageUrl) { avatarRequest(context, imageUrl) },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.size(size),
            )
        }
    }
}

/** Every face decodes at the largest avatar's size (96dp at 3x). */
private const val AVATAR_DECODE_PX = 288

/**
 * One request per picture, whatever size the face is drawn at: a face loaded once
 * (Friends) is in memory for every other place (the send sheet), so it appears at
 * once instead of behind its monogram while it loads again at another size.
 */
private fun avatarRequest(context: PlatformContext, url: String): ImageRequest =
    ImageRequest.Builder(context)
        .data(url)
        .size(AVATAR_DECODE_PX)
        .memoryCacheKey(url)
        .placeholderMemoryCacheKey(url)
        .build()

/**
 * A face's fallback tone: top and bottom of its gradient and its label, for light
 * and dark surfaces. Muted (chroma 22 to 30) and kept away from whisp's meaning
 * hues, the violet signal and the orchid video tone (290 to 320): a resting face
 * never looks unread.
 * Every label is at least 4.5:1 on both stops.
 */
@Immutable
data class AvatarTone(val light: Triple<Color, Color, Color>, val dark: Triple<Color, Color, Color>) {
    companion object {
        // Material Color Utilities tonal palettes at hues 250, 225, 195, 150, 115,
        // 85 and 5, then whisp's brand neutral (oklch hue 285.9, chroma 0.005):
        // light tones 92 / 80 with a tone 25 label, dark 42 / 28 with 92.
        val All = listOf(
            AvatarTone(Triple(Color(0xFFD9EAFF), Color(0xFFA6CAF1), Color(0xFF273D53)), Triple(Color(0xFF4F657D), Color(0xFF1F4565), Color(0xFFD9EAFF))),
            AvatarTone(Triple(Color(0xFFCAEEFE), Color(0xFF98CEE5), Color(0xFF1C404C)), Triple(Color(0xFF466876), Color(0xFF00485C), Color(0xFFCAEEFE))),
            AvatarTone(Triple(Color(0xFFC5F0EE), Color(0xFF91D2D0), Color(0xFF184241)), Triple(Color(0xFF426A69), Color(0xFF004B4A), Color(0xFFC5F0EE))),
            AvatarTone(Triple(Color(0xFFD2F0CF), Color(0xFFA5D2A6), Color(0xFF28412A)), Triple(Color(0xFF4F6A50), Color(0xFF234A29), Color(0xFFD2F0CF))),
            AvatarTone(Triple(Color(0xFFEAECB8), Color(0xFFC7CB87), Color(0xFF3B3E19)), Triple(Color(0xFF63663D), Color(0xFF41450F), Color(0xFFEAECB8))),
            AvatarTone(Triple(Color(0xFFFFE5B6), Color(0xFFE5C27C), Color(0xFF4A3913)), Triple(Color(0xFF756037), Color(0xFF563E03), Color(0xFFFFE5B6))),
            AvatarTone(Triple(Color(0xFFFFE1E5), Color(0xFFFBB3C2), Color(0xFF553139)), Triple(Color(0xFF825861), Color(0xFF65323F), Color(0xFFFFE1E5))),
            AvatarTone(Triple(Color(0xFFE4E4E8), Color(0xFFC8C8CE), Color(0xFF2F2F33)), Triple(Color(0xFF5E5E64), Color(0xFF46464C), Color(0xFFE4E4E8))),
        )

        /** The tone for [id]: stable across launches and devices (djb2, as on iOS). */
        fun of(id: String): AvatarTone {
            var hash = 5381L
            for (char in id) hash = ((hash shl 5) + hash + char.code) and 0xFFFFFFFFL
            return All[(hash % All.size).toInt().absoluteValue]
        }
    }
}

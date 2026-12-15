package whisp.chat.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import whisp.chat.core.MediaKind
import whisp.chat.ui.app.pageAmbientMotion
import whisp.chat.ui.theme.WhispContrast
import whisp.chat.ui.theme.WhispTheme

/** Turn time of an unread cookie (spec 2.6). */
private const val COOKIE_TURN_MS = 14_000

/** Ring stroke, and the gap between ring and face. */
private val RingStroke = 3.dp
private val RingGap = 2.5.dp

/** Room around the face for the ring: what [EmberAvatar] adds to [size] on each side. */
val EmberAvatarInset: Dp = RingStroke + RingGap + 1.dp

/**
 * Every person and group face in whisp, wearing its [AvatarRing] state: a turning
 * accent cookie with a halo while whisps wait, a wavy ring while sending, ash and
 * red for stalled and failed sends, desaturated when they need to update.
 *
 * [size] is the face; the component is [size] + 2 x [EmberAvatarInset] so rings
 * never shift layout. Decorative: the row or rail item owns the label.
 *
 * [restShape] is the face's resting silhouette (circle for people, clover for
 * groups); [unreadShape] is what it becomes while whisps wait. [face] draws the
 * picture unclipped; this component clips it.
 */
@Composable
fun EmberAvatar(
    ring: AvatarRing,
    size: Dp,
    modifier: Modifier = Modifier,
    showCount: Boolean = false,
    restShape: RoundedPolygon = MaterialShapes.Circle,
    unreadShape: RoundedPolygon = MaterialShapes.Cookie9Sided,
    /** 0..1: an unread cookie relaxing back to [restShape] (rail tap, before the viewer opens). */
    settle: Float = 0f,
    /**
     * True when [face] turns with the shape and keeps its own parts upright via
     * [LocalFaceTurn] (a group's faces ride the clover's leaves). False keeps the
     * whole face upright while the shape turns behind it.
     */
    faceTurns: Boolean = false,
    face: @Composable BoxScope.() -> Unit,
) {
    val brand = WhispTheme.brand
    val scheme = MaterialTheme.colorScheme
    val ambient = pageAmbientMotion
    val unread = ring as? AvatarRing.Unread
    val darkSurface = scheme.surface.luminance() < 0.5f
    // Photo and video share the accent; the play glyph in the status line tells them apart.
    val accent = brand.signal
    // The sweep's sheen stays at 3:1 on its surface: deeper on light, lilac on dark.
    val sheen = if (darkSurface) brand.signalLight else brand.signalDeep

    // Delivered pulse: a whisp you were sending landed while you watched.
    val pulse = remember { Animatable(0f) }
    var previous by remember { mutableStateOf(ring) }
    val haptics = rememberWhispHaptics()
    LaunchedEffect(ring) {
        val landed = previous is AvatarRing.Sending && ring == AvatarRing.Sent
        previous = ring
        if (landed && ambient) {
            haptics.confirm()
            pulse.animateTo(1f, tween(180))
            pulse.animateTo(0f, tween(270))
        }
    }

    val rotation = if (unread != null && ambient) {
        val turn = rememberInfiniteTransition(label = "ember-cookie")
        turn.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(COOKIE_TURN_MS, easing = LinearEasing), RepeatMode.Restart),
            label = "turn",
        )
    } else {
        null
    }
    val restOutline = restShape.toShape()
    val unreadOutline = unreadShape.toShape()
    val total = size + EmberAvatarInset * 2
    // Increased contrast thickens rings into the gap; the outer edge stays put (spec 9.6).
    val contrast = WhispTheme.contrast
    val stroke = if (contrast == WhispContrast.Standard) RingStroke else RingStroke + 1.dp

    Box(
        modifier = modifier
            .size(total)
            .clearAndSetSemantics {}
            .drawWithCache {
                val inset = EmberAvatarInset.toPx()
                when (ring) {
                    is AvatarRing.Unread -> {
                        val weight = UnreadWeight.of(ring.count, darkSurface, contrast)
                        val radius = this.size.minDimension / 2 * 1.35f
                        val centerOffset = androidx.compose.ui.geometry.Offset(this.size.width / 2f, this.size.height / 2f)
                        val haloBrush = Brush.radialGradient(
                            0f to accent.copy(alpha = weight.halo),
                            0.7f to accent.copy(alpha = weight.halo / 2),
                            1f to Color.Transparent,
                            center = centerOffset,
                            radius = radius,
                        )
                        val strokePx = weight.stroke.toPx()
                        val outlineScale = (this.size.minDimension - strokePx) / (this.size.minDimension - inset * 2)
                        val faceSize = androidx.compose.ui.geometry.Size(this.size.width - inset * 2, this.size.height - inset * 2)
                        val outline = unreadOutline.createOutline(faceSize, layoutDirection, this)
                        val sweepBrush = Brush.sweepGradient(
                            listOf(accent, sheen, accent),
                            center = androidx.compose.ui.geometry.Offset(faceSize.width / 2, faceSize.height / 2),
                        )
                        val outlineStroke = Stroke(strokePx / outlineScale)
                        onDrawBehind {
                            drawCircle(brush = haloBrush, radius = radius)
                            rotate(rotation?.value ?: 0f) {
                                scale(outlineScale) {
                                    translate(inset, inset) {
                                        drawOutline(outline, brush = sweepBrush, style = outlineStroke)
                                    }
                                }
                            }
                        }
                    }
                    AvatarRing.Paused -> {
                        val color = scheme.onSurfaceVariant.copy(alpha = 0.45f)
                        val r = this.size.minDimension / 2 - stroke.toPx() / 2
                        val s = Stroke(2.dp.toPx())
                        onDrawBehind { drawCircle(color = color, radius = r, style = s) }
                    }
                    AvatarRing.Failed -> {
                        val color = scheme.error
                        val r = this.size.minDimension / 2 - stroke.toPx() / 2
                        val s = Stroke(stroke.toPx())
                        onDrawBehind { drawCircle(color = color, radius = r, style = s) }
                    }
                    AvatarRing.Sent -> {
                        val color = scheme.primary
                        val r = this.size.minDimension / 2 - stroke.toPx() / 2
                        val s = Stroke(1.5.dp.toPx())
                        onDrawBehind { drawCircle(color = color, radius = r, style = s) }
                    }
                    // On dark cards a faded gray face needs an edge to stay anchored (3:1).
                    AvatarRing.NeedsUpdate -> if (darkSurface) {
                        val color = scheme.outlineVariant
                        val r = (this.size.minDimension - inset * 2) / 2 + 1.dp.toPx()
                        val s = Stroke(1.dp.toPx())
                        onDrawBehind { drawCircle(color = color, radius = r, style = s) }
                    } else {
                        onDrawBehind {}
                    }
                    else -> onDrawBehind {}
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        if (ring is AvatarRing.Sending) {
            val color = if (ring.retrying) scheme.onSurfaceVariant else scheme.primary
            val track = scheme.onSurfaceVariant.copy(alpha = 0.2f)
            if (ambient) {
                CircularWavyProgressIndicator(color = color, trackColor = track, modifier = Modifier.size(total))
            } else {
                CircularWavyProgressIndicator(progress = { 0.28f }, color = color, trackColor = track, modifier = Modifier.size(total))
            }
        }
        val desaturate = ring == AvatarRing.NeedsUpdate
        Box(
            modifier = Modifier
                .size(size)
                .graphicsLayer {
                    val turn = rotation?.value ?: 0f
                    rotationZ = turn
                    val morphProgress = (if (unread != null) 1f - settle else pulse.value).coerceIn(0f, 1f)
                    // Reuse cached static shapes when not mid-morph so rotation never re-tessellates polygons,
                    // and fetch cached Morph instances lazily only during active morph transitions.
                    shape = when {
                        morphProgress <= 0f -> restOutline
                        unread != null && morphProgress >= 1f -> unreadOutline
                        else -> MorphShape(
                            if (unread != null) CachedShapes.morph(restShape, unreadShape) else CachedShapes.morph(restShape, MaterialShapes.SoftBurst),
                            morphProgress,
                        )
                    }
                    clip = true
                }
                .then(if (desaturate) Modifier.desaturated(alpha = if (darkSurface) 0.75f else 0.55f) else Modifier),
            contentAlignment = Alignment.Center,
        ) {
            if (faceTurns) {
                // The clip turns; the faces orbit with it, each placed by the turn and kept upright.
                Box(Modifier.graphicsLayer { rotationZ = -(rotation?.value ?: 0f) }, contentAlignment = Alignment.Center) {
                    CompositionLocalProvider(LocalFaceTurn provides { rotation?.value ?: 0f }) { face() }
                }
            } else {
                Box(
                    Modifier.graphicsLayer { rotationZ = -(rotation?.value ?: 0f) },
                    contentAlignment = Alignment.Center,
                    content = face,
                )
            }
        }
        CornerBadge(ring, showCount, Modifier.align(Alignment.TopEnd))
    }
}

/** Grayscale and faded: someone who cannot receive whisps yet. */
private fun Modifier.desaturated(alpha: Float): Modifier = drawWithCache {
    val paint = Paint().apply {
        colorFilter = ColorFilter.colorMatrix(ColorMatrix().apply { setToSaturation(0f) })
        this.alpha = alpha
    }
    onDrawWithContent {
        drawIntoCanvas { canvas ->
            canvas.saveLayer(size.toRect(), paint)
            drawContent()
            canvas.restore()
        }
    }
}

/** One corner badge, by priority: failed > needs update > paused > count. */
@Composable
private fun CornerBadge(ring: AvatarRing, showCount: Boolean, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    when (ring) {
        AvatarRing.Failed -> GlyphBadge(Icons.Rounded.PriorityHigh, scheme.error, scheme.onError, modifier)
        AvatarRing.NeedsUpdate -> GlyphBadge(Icons.Rounded.Download, scheme.secondaryContainer, scheme.onSecondaryContainer, modifier)
        AvatarRing.Paused -> GlyphBadge(Icons.Rounded.Pause, scheme.surfaceContainerHighest, scheme.onSurfaceVariant, modifier)
        is AvatarRing.Unread -> if (showCount) CountBadge(ring.count, modifier.offset(x = 2.dp, y = (-2).dp))
        else -> Unit
    }
}

@Composable
private fun GlyphBadge(icon: androidx.compose.ui.graphics.vector.ImageVector, container: Color, content: Color, modifier: Modifier) {
    Box(
        modifier
            .size(22.dp)
            .border(2.dp, MaterialTheme.colorScheme.surface, CircleShape)
            .padding(2.dp)
            .background(container, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = content, modifier = Modifier.size(13.dp))
    }
}

/** Unread count capsule: the accent with white digits (4.84:1), for photos and videos alike. Tabular rounded digits. */
@Composable
fun CountBadge(count: Int, modifier: Modifier = Modifier) {
    val brand = WhispTheme.brand
    val container = brand.signal
    val content = brand.onSignal
    // Fixed size: a count is part of the avatar, not running text.
    val fontSize = with(LocalDensity.current) { 12.dp.toSp() }
    Box(
        modifier = modifier
            .defaultMinSize(minWidth = 22.dp, minHeight = 22.dp)
            .background(container, RoundedCornerShape(50))
            .padding(horizontal = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = if (count > 99) "99+" else count.toString(),
            color = content,
            fontSize = fontSize,
            lineHeight = fontSize,
            fontWeight = FontWeight.Bold,
            style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
        )
    }
}

/** A person's face in an [EmberAvatar]. */
@Composable
fun PersonEmberAvatar(
    name: String,
    id: String,
    imageUrl: String?,
    ring: AvatarRing,
    size: Dp,
    modifier: Modifier = Modifier,
    showCount: Boolean = false,
    settle: Float = 0f,
) {
    EmberAvatar(ring = ring, size = size, modifier = modifier, showCount = showCount, settle = settle) {
        Avatar(name = name, id = id, imageUrl = imageUrl, size = size, shape = androidx.compose.ui.graphics.RectangleShape)
    }
}

/**
 * A navigation or action badge in the violet signal with white digits. Fixed size: at large font
 * scales a growing badge would clip against the bar.
 */
@Composable
fun EmberBadge(count: Int, modifier: Modifier = Modifier) {
    val brand = WhispTheme.brand
    val fontSize = with(LocalDensity.current) { 11.dp.toSp() }
    androidx.compose.material3.Badge(containerColor = brand.signal, contentColor = brand.onSignal, modifier = modifier) {
        Text(
            if (count > 99) "99+" else count.toString(),
            fontSize = fontSize,
            lineHeight = fontSize,
            fontWeight = FontWeight.Bold,
        )
    }
}

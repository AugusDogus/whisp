package whisp.chat.ui.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import whisp.chat.core.Account
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.compose.ui.util.lerp as lerpFloat

/** How far the navigation bar overlaps a page drawn under it; lists add it to their bottom padding. */
val LocalBarOverlap = compositionLocalOf { 0.dp }

/** Drags along the navigation bar turn the home pager. */
interface PagerScrub {
    /** Moves the pager by [pages] (positive toward Profile). */
    fun drag(pages: Float)

    /** Settles the pager on the nearest page. */
    fun release()
}

/** The bar's height above the gesture inset: 4 + the 56dp tabs + 4, lifted 10 off the inset. */
val FloatingNavBarHeight: Dp = 4.dp + 56.dp + 4.dp + 10.dp

/**
 * The phone navigation bar: Friends, Camera and Profile on a frosted floating capsule
 * (a blur of the page under a thin tonal tint, an elevation shadow and a hairline edge),
 * with a selector the size of a tab.
 *
 * Over the camera ([surface] 0) the capsule is gone and the tabs sit on the page; it
 * fades and settles in as the pages turn toward Friends or Profile. The tabs never move.
 * The selector rides the pager's [position], stretches a little with its speed and
 * swells under a finger (also on the current tab); over the camera it rests hidden
 * and shows while the pages move or the bar is touched. Inside the selector the glyphs
 * are filled and bright, outside outlined and dim, so a glyph changes as the
 * selector's edge passes over it. Dragging along the bar turns the pages ([scrub]).
 *
 * The capsule and selector began from Kyant's LiquidBottomTabs sample (Apache-2.0).
 */
/** Below this [FloatingNavBar] surface the capsule (and its backdrop blur) is not drawn. */
internal const val FloatingNavBarCapsuleThreshold = 0.005f

@Composable
fun FloatingNavBar(
    backdrop: LayerBackdrop,
    /** How much of the capsule shows: 0 over the camera, 1 elsewhere. */
    surface: () -> Float,
    position: () -> Float,
    selected: TopLevel,
    /** How much of the camera's media is under the bar: the glyphs turn white over it. */
    media: () -> Float,
    unreadCount: Int,
    account: Account,
    onSelect: (TopLevel) -> Unit,
    scrub: PagerScrub?,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val direction = if (rtl) -1f else 1f
    val currentSurface by rememberUpdatedState(surface)
    val currentPosition by rememberUpdatedState(position)
    val currentMedia by rememberUpdatedState(media)
    val velocity = rememberVelocity { currentPosition() }
    val press = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val selectorScaleX = { lerpFloat(1f, 1.06f, press.value) * (1f + (abs(velocity.value) * 0.08f).coerceAtMost(0.16f)) }
    val selectorScaleY = { lerpFloat(1f, 1.06f, press.value) * (1f - (abs(velocity.value) * 0.04f).coerceAtMost(0.08f)) }
    // Over the camera the selector rests hidden; it shows while the pages move or the
    // bar is touched and fades out shortly after the camera settles.
    val moving = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        snapshotFlow { press.value > 0.01f || abs(velocity.value) > 0.05f }.collectLatest { now ->
            if (now) {
                moving.animateTo(1f, spring(stiffness = 1500f))
            } else {
                delay(350)
                moving.animateTo(0f, spring(stiffness = 120f))
            }
        }
    }
    val selectorAlpha = { maxOf(currentSurface().coerceIn(0f, 1f), moving.value) }
    val lift = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() + 10.dp
    // Enough tint to read the tabs, thin enough to see the page's blur through it.
    val tint = scheme.surfaceContainer.copy(alpha = 0.55f)
    val edge = scheme.outlineVariant.copy(alpha = 0.35f)
    // Skip the expensive 32dp backdrop blur when the capsule is invisible over the camera.
    val showCapsule by remember { derivedStateOf { currentSurface() > FloatingNavBarCapsuleThreshold } }
    Box(
        modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, bottom = lift),
    ) {
        if (showCapsule) {
            Box(
                Modifier
                    .matchParentSize()
                    .graphicsLayer {
                        val v = currentSurface().coerceIn(0f, 1f)
                        alpha = v
                        // It settles into place as it appears.
                        val s = lerpFloat(0.94f, 1f, v)
                        scaleX = s
                        scaleY = s
                    }
                    .drawBackdrop(
                        backdrop = backdrop,
                        shape = { Capsule() },
                        effects = { blur(32.dp.toPx()) },
                        highlight = null,
                        // Material's level-2 elevation.
                        shadow = { Shadow(radius = 12.dp, offset = DpOffset(0.dp, 3.dp), color = Color.Black.copy(alpha = 0.18f)) },
                        onDrawSurface = { drawRect(tint) },
                        // A hairline edge so the capsule holds its shape over light pages.
                        onDrawFront = {
                            drawRoundRect(edge, cornerRadius = CornerRadius(size.height / 2f), style = Stroke(width = 1.dp.toPx()))
                        },
                    ),
            )
        }
        Box(
            Modifier
                .fillMaxWidth()
                .pointerInput(Unit) {
                    awaitEachGesture {
                        awaitFirstDown(requireUnconsumed = false)
                        scope.launch { press.animateTo(1f, spring(dampingRatio = 0.6f, stiffness = 500f)) }
                        do {
                            val event = awaitPointerEvent()
                        } while (event.changes.any { it.pressed })
                        scope.launch { press.animateTo(0f, spring(dampingRatio = 0.6f, stiffness = 300f)) }
                    }
                }
                .pointerInput(scrub, direction) {
                    if (scrub == null) return@pointerInput
                    val cell = size.width / TopLevel.entries.size.toFloat()
                    detectHorizontalDragGestures(
                        onDragEnd = { scrub.release() },
                        onDragCancel = { scrub.release() },
                    ) { change, dx ->
                        change.consume()
                        scrub.drag(direction * dx / cell)
                    }
                }
                .padding(4.dp),
        ) {
            // Avoid BoxWithConstraints subcomposition and layout-phase offsets: size the selector
            // directly to 1/N width and slide it in the GPU graphicsLayer on every swipe frame.
            Box(Modifier.fillMaxWidth().height(TabHeight)) {
                // The selector's outline, scaled about its centre as the selector is.
                val selectorPath = remember { Path() }
                val selectorOutline = { width: Float, height: Float ->
                    val cellPx = width / TopLevel.entries.size
                    val center = cellPx * (currentPosition() + 0.5f)
                    val cx = if (rtl) width - center else center
                    val cy = height / 2f
                    val w = cellPx * selectorScaleX()
                    val h = height * selectorScaleY()
                    selectorPath.reset()
                    selectorPath.addRoundRect(RoundRect(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f, CornerRadius(h / 2f)))
                    selectorPath
                }
                // The glyphs' colors step in tenths: the bar recomposes ten times across a
                // swipe to the camera, not on every frame.
                val glyphMedia by remember { derivedStateOf { (currentMedia() * 10f).roundToInt() / 10f } }
                Box(
                    Modifier
                        .fillMaxWidth(1f / TopLevel.entries.size)
                        .height(TabHeight)
                        .graphicsLayer {
                            translationX = direction * size.width * currentPosition()
                            scaleX = selectorScaleX()
                            scaleY = selectorScaleY()
                            alpha = selectorAlpha()
                        }
                        .drawBehind {
                            val m = currentMedia()
                            val container = lerp(scheme.secondaryContainer, Color.White.copy(alpha = 0.22f), m)
                            val stateLayer = lerp(scheme.onSecondaryContainer, Color.White, m)
                            val r = CornerRadius(size.height / 2f)
                            drawRoundRect(container, cornerRadius = r)
                            // Material's pressed state layer.
                            drawRoundRect(stateLayer, cornerRadius = r, alpha = 0.10f * press.value)
                        },
                )
                // Outside the selector: outlined, dim glyphs. These carry the taps and semantics.
                Tabs(
                    selected = selected,
                    media = glyphMedia,
                    unreadCount = unreadCount,
                    account = account,
                    onSelect = onSelect,
                    filled = false,
                    modifier = Modifier.drawWithContent {
                        clipPath(selectorOutline(size.width, size.height), ClipOp.Difference) { this@drawWithContent.drawContent() }
                    },
                )
                // Inside the selector: filled, bright glyphs, a little larger under a finger.
                Tabs(
                    selected = selected,
                    media = glyphMedia,
                    unreadCount = unreadCount,
                    account = account,
                    onSelect = null,
                    filled = true,
                    scale = { lerpFloat(1f, 1.06f, press.value) },
                    modifier = Modifier
                        .clearAndSetSemantics {}
                        .drawWithContent {
                            clipPath(selectorOutline(size.width, size.height)) { this@drawWithContent.drawContent() }
                        },
                )
            }
        }
    }
}

/** How fast [position] moves, in pages per second, easing back to zero when it rests. */
@Composable
private fun rememberVelocity(position: () -> Float): Animatable<Float, *> {
    val velocity = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        var lastPosition = position()
        var lastTime = System.nanoTime()
        snapshotFlow { position() }.collectLatest { p ->
            val now = System.nanoTime()
            val seconds = (now - lastTime) / 1e9f
            if (seconds > 0f && seconds < 0.1f) velocity.snapTo(lerpFloat(velocity.value, (p - lastPosition) / seconds, 0.5f))
            lastPosition = p
            lastTime = now
            // Wait two frames before springing back so mid-swipe frames don't churn spring coroutines.
            delay(32)
            velocity.animateTo(0f, spring(dampingRatio = 1f, stiffness = 200f))
        }
    }
    return velocity
}

/**
 * Friends, Camera and Profile in a row, all [filled] (selected glyphs, bright) or all
 * outlined and dim. [onSelect] null draws them without taps or semantics.
 */
@Composable
private fun Tabs(
    selected: TopLevel,
    media: Float,
    unreadCount: Int,
    account: Account,
    onSelect: ((TopLevel) -> Unit)?,
    filled: Boolean,
    modifier: Modifier = Modifier,
    scale: () -> Float = { 1f },
) {
    val scheme = MaterialTheme.colorScheme
    val color = if (filled) {
        lerp(scheme.onSecondaryContainer, Color.White, media)
    } else {
        lerp(scheme.onSurfaceVariant, Color.White.copy(alpha = 0.85f), media)
    }
    Row(modifier.fillMaxWidth().selectableGroup()) {
        TopLevel.entries.forEach { tab ->
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
                modifier = Modifier
                    .weight(1f)
                    .height(TabHeight)
                    .then(
                        if (onSelect == null) {
                            Modifier
                        } else {
                            Modifier.selectable(
                                selected = tab == selected,
                                onClick = { onSelect(tab) },
                                role = Role.Tab,
                                interactionSource = null,
                                indication = null,
                            )
                        },
                    )
                    .graphicsLayer {
                        val s = scale()
                        scaleX = s
                        scaleY = s
                    },
            ) {
                Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
                    CompositionLocalProvider(LocalContentColor provides color) {
                        TabIcon(tab, filled, unreadCount, account, color)
                    }
                }
                Text(stringResource(tab.label), style = MaterialTheme.typography.labelSmall, color = color)
            }
        }
    }
}

private val TabHeight: Dp = 56.dp

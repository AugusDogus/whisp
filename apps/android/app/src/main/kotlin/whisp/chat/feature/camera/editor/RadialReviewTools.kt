package whisp.chat.feature.camera.editor

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.VerticalDivider
import androidx.compose.ui.text.style.TextOverflow
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.GroupAvatar
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AddReaction
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import whisp.chat.R
import whisp.chat.feature.camera.ArcAction
import whisp.chat.feature.camera.ToolArc
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imeAnimationSource
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import whisp.chat.feature.camera.GallerySave
import whisp.chat.feature.camera.Mark
import whisp.chat.feature.send.SendTarget
import whisp.chat.ui.components.rememberWhispHaptics
import whisp.chat.ui.theme.LocalReduceMotion

internal data class ArcKeyboardMotion(val bend: Float, val extraLift: Dp)

/** Follow the keyboard up. On dismissal, let the arc finish settling even
 * after Android has removed the IME insets and the text field is gone. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun arcKeyboardMotion(): ArcKeyboardMotion {
    val density = LocalDensity.current
    val ime = WindowInsets.ime.getBottom(density)
    val target = WindowInsets.imeAnimationTarget.getBottom(density)
    val source = WindowInsets.imeAnimationSource.getBottom(density)
    val navigation = WindowInsets.navigationBars.getBottom(density)
    val closing = target == 0
    val start = remember(closing) { (maxOf(ime, source) - navigation).coerceAtLeast(0) }
    val settle = remember { Animatable(if (ime == 0) 1f else 0f) }
    val reduced = LocalReduceMotion.current
    LaunchedEffect(closing, reduced) {
        when {
            !closing -> settle.snapTo(0f)
            reduced || start == 0 -> settle.snapTo(1f)
            else -> settle.animateTo(1f, tween(380, easing = CubicBezierEasing(0.25f, 0.1f, 0.25f, 1f)))
        }
    }
    if (!closing) {
        val bend = if (reduced) 0f else 1f - ime.toFloat() / maxOf(ime, target)
        return ArcKeyboardMotion(bend, 0.dp)
    }
    val lift = start * (1f - settle.value) - (ime - navigation).coerceAtLeast(0)
    return ArcKeyboardMotion(settle.value, with(density) { lift.coerceAtLeast(0f).toDp() })
}

/** Clockwise from the top. Send is a separate button, never a wheel selection. */
private enum class Tool(val icon: ImageVector, val label: Int, val title: Int = label) {
    Text(Icons.Rounded.TextFields, R.string.caption_add, R.string.wheel_text),
    Draw(Icons.Rounded.Draw, R.string.markup_open),
    Emote(Icons.Rounded.AddReaction, R.string.markup_emotes),
    Save(Icons.Rounded.Download, R.string.review_save, R.string.wheel_save),
}

@Composable
internal fun RadialReviewTools(
    arc: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    enabled: Boolean,
    gallerySave: GallerySave,
    onText: () -> Unit,
    onDraw: () -> Unit,
    onEmote: (Mark) -> Unit,
    onSave: () -> Unit,
    target: SendTarget?,
    onChoose: () -> Unit,
    onClear: () -> Unit,
    sendButton: @Composable () -> Unit,
) {
    val saved = gallerySave == GallerySave.Saved
    val openPicker = rememberEmotePicker(onEmote)
    val select: (Tool) -> Unit = {
        when (it) {
            Tool.Text -> onText()
            Tool.Draw -> onDraw()
            Tool.Emote -> openPicker()
            Tool.Save -> if (!saved) onSave()
        }
    }
    if (arc) {
        ToolArc(expanded, onToggle, enabled, gallerySave, select, target, onChoose, onClear, sendButton)
    } else {
        val colors = MaterialTheme.colorScheme
        val surface = Brush.verticalGradient(
            listOf(colors.surfaceContainerHighest.copy(alpha = 0.74f), colors.surface.copy(alpha = 0.84f)),
        )
        ToolWheel(saved, surface, select, sendButton)
    }
}

@Composable
private fun ToolArc(
    expanded: Boolean,
    onToggle: () -> Unit,
    enabled: Boolean,
    gallerySave: GallerySave,
    select: (Tool) -> Unit,
    target: SendTarget?,
    onChoose: () -> Unit,
    onClear: () -> Unit,
    sendButton: @Composable () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val reduced = LocalReduceMotion.current
    val duration = if (reduced) 0 else if (expanded) 180 else 140
    val turn by animateFloatAsState(
        if (expanded && !reduced) 90f else 0f, tween(duration, easing = LinearOutSlowInEasing), label = "Tool sliders",
    )
    val toggle: @Composable () -> Unit = {
        val toggle = stringResource(if (expanded) R.string.wheel_collapse else R.string.wheel_expand)
        Surface(
            onClick = onToggle,
            enabled = enabled,
            shape = CircleShape,
            color = colors.surfaceContainerLow.copy(alpha = 0.96f),
            contentColor = colors.onSurface,
            border = BorderStroke(1.dp, colors.onSurface.copy(alpha = 0.14f)),
            modifier = Modifier.size(56.dp).semantics { contentDescription = toggle },
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Tune, null, Modifier.graphicsLayer { rotationZ = turn })
            }
        }
    }
    BoxWithConstraints {
        if (maxWidth >= 588.dp) {
            Row(
                Modifier.width(if (target == null) 356.dp else 588.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                toggle()
                AnimatedVisibility(
                    visible = expanded,
                    enter = fadeIn(tween(duration)) + expandHorizontally(tween(duration), expandFrom = Alignment.Start),
                    exit = fadeOut(tween(duration)) + shrinkHorizontally(tween(duration), shrinkTowards = Alignment.Start),
                ) {
                    ArcTools(gallerySave, enabled && expanded, select, Modifier.padding(start = 10.dp), flat = true)
                }
                if (target != null) {
                    Spacer(Modifier.width(10.dp))
                    ReviewRecipient(target, enabled, onChoose, onClear, Modifier.widthIn(max = 222.dp))
                }
                Spacer(Modifier.width(10.dp))
                sendButton()
            }
        } else {
            val motion = arcKeyboardMotion()
            val bend = motion.bend
            val inset = 8.dp + (8.dp + ToolArc.sendPadding + ToolArc.inset) * bend
            val crown = inset + ToolArc(bend = bend).height - 28.dp
            val progress by animateFloatAsState(
                if (expanded) 1f else 0f,
                tween(if (reduced) 0 else if (expanded) 240 else 200, easing = FoldEasing),
                label = "Fold tools",
            )
            Box(Modifier.padding(bottom = motion.extraLift).width(ToolArc.width), contentAlignment = Alignment.BottomCenter) {
                ArcTools(
                    gallerySave, enabled && expanded, select,
                    Modifier.padding(bottom = inset), flat = false, bend = bend,
                    progress = { progress },
                )
                Box(
                    Modifier.padding(bottom = crown - 24.dp)
                        .offset { IntOffset(0, (10.dp.toPx() * (1 - progress)).roundToInt()) }
                        .size(if (expanded) 48.dp else 76.dp, 48.dp)
                        .clickable(
                            interactionSource = null,
                            indication = ripple(bounded = false, radius = 14.dp),
                            enabled = enabled, role = Role.Button, onClick = onToggle,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Canvas(Modifier.size(32.dp)) {
                        drawCircle(colors.onSurface.copy(alpha = 0.15f * progress))
                    }
                    Icon(
                        Icons.Rounded.KeyboardArrowDown,
                        stringResource(if (expanded) R.string.wheel_collapse else R.string.wheel_expand),
                        Modifier.graphicsLayer { rotationZ = 180f * (1 - progress) },
                        tint = colors.onSurface,
                    )
                }
                ArcAction(bend, sendButton)
            }
        }
    }
}

@Composable
internal fun ReviewRecipient(
    target: SendTarget,
    enabled: Boolean,
    onChoose: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier,
    compact: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val choose = stringResource(R.string.review_choose_recipients)
    Row(
        modifier.clip(CircleShape).background(colors.surfaceContainerLow.copy(alpha = 0.96f)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            Modifier.weight(1f, fill = false)
                .height(if (compact) 48.dp else 56.dp)
                .clickable(enabled, onClickLabel = choose, role = Role.Button, onClick = onChoose)
                .padding(start = 10.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            when (target) {
                is SendTarget.Friend -> Avatar(target.name, target.id, target.imageUrl, size = 26.dp, shape = CircleShape)
                is SendTarget.Group -> GroupAvatar(emptyList(), size = 26.dp)
            }
            Text(
                target.name, modifier = Modifier.weight(1f, fill = false), maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = colors.onSurface, style = MaterialTheme.typography.labelLarge,
            )
            Icon(Icons.Rounded.KeyboardArrowDown, null, Modifier.size(18.dp), tint = colors.onSurface)
        }
        VerticalDivider(Modifier.height(20.dp), color = colors.onSurface.copy(alpha = 0.24f))
        IconButton(onClick = onClear, enabled = enabled, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Rounded.Close, stringResource(R.string.camera_clear_target), Modifier.size(18.dp), tint = colors.onSurface)
        }
    }
}

private val FoldEasing = CubicBezierEasing(0.22f, 0.08f, 0.16f, 1f)

@Composable
private fun ArcTools(
    gallerySave: GallerySave,
    enabled: Boolean,
    select: (Tool) -> Unit,
    modifier: Modifier,
    flat: Boolean,
    bend: Float = 1f,
    progress: () -> Float = { 1f },
) {
    val colors = MaterialTheme.colorScheme
    val visible by remember(progress) { derivedStateOf { progress() > 0.25f } }
    val interactive by remember(progress) { derivedStateOf { progress() > 0.8f } }
    val height = if (flat) 56.dp else ToolArc(bend = bend).height
    Box(modifier.size(if (flat) 224.dp else ToolArc.width, height), contentAlignment = Alignment.Center) {
        val surface = colors.surfaceContainerLow.copy(alpha = 0.96f)
        Canvas(Modifier.matchParentSize()) {
            if (flat) {
                drawRoundRect(surface, cornerRadius = androidx.compose.ui.geometry.CornerRadius(28.dp.toPx()))
            } else {
                ToolArc.draw(this, progress(), bend, surface)
            }
        }
        if (!visible) return@Box
        Tool.entries.forEach { tool ->
            // Leave the central slot for the fold control.
            val slot = if (tool.ordinal < 2) tool.ordinal else tool.ordinal + 1
            val position = if (flat) {
                Modifier.offset(x = (56 * tool.ordinal - 84).dp)
            } else {
                Modifier.offset {
                    val open = progress()
                    IntOffset(
                        ToolArc.slotX(open, slot).dp.roundToPx(),
                        (ToolArc.slotY(open, bend, slot).dp - height / 2).roundToPx(),
                    )
                }.graphicsLayer {
                    val reveal = ((progress() - 0.25f) / 0.6f).coerceIn(0f, 1f)
                    alpha = reveal
                    scaleX = 0.55f + 0.45f * reveal
                    scaleY = scaleX
                }
            }
            val save = if (tool == Tool.Save) gallerySave else GallerySave.Ready
            IconButton(
                onClick = { select(tool) },
                enabled = enabled && interactive && save == GallerySave.Ready,
                modifier = position.size(48.dp),
            ) {
                when (save) {
                    GallerySave.Saving -> {
                        val saving = stringResource(R.string.review_arc_saving)
                        CircularProgressIndicator(
                            Modifier.size(22.dp).semantics { contentDescription = saving },
                            color = colors.onSurface, strokeWidth = 2.dp,
                        )
                    }
                    GallerySave.Saved -> Icon(Icons.Rounded.DownloadDone, stringResource(R.string.review_saved_check), tint = colors.onSurface)
                    GallerySave.Ready -> Icon(tool.icon, stringResource(tool.label), tint = colors.onSurface)
                }
            }
        }
    }
}

private fun wheelChoice(delta: Offset, radius: Float): Tool? {
    if (delta.getDistance() !in radius * 0.4f..radius) return null
    val (x, y) = delta
    if (abs(abs(x) - abs(y)) < radius * 0.027f) return null
    return if (abs(x) > abs(y)) {
        if (x > 0) Tool.Draw else Tool.Save
    } else {
        if (y > 0) Tool.Emote else Tool.Text
    }
}

@Composable
private fun ToolWheel(
    saved: Boolean,
    surface: Brush,
    select: (Tool) -> Unit,
    sendButton: @Composable () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var tracking by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf<Tool?>(null) }
    val haptics = rememberWhispHaptics()
    val onSelect by rememberUpdatedState<(Tool) -> Unit> { tool ->
        expanded = false
        select(tool)
    }
    val colors = MaterialTheme.colorScheme
    val reduceMotion = LocalReduceMotion.current
    val open = expanded || tracking
    val reveal by animateFloatAsState(
        if (open) 1f else 0f,
        tween(if (reduceMotion) 0 else if (open) 120 else 90, easing = LinearOutSlowInEasing),
        label = "Tool wheel",
    )
    val press = if (tracking && !reduceMotion) 0.92f else 1f
    val toggle = stringResource(if (expanded) R.string.wheel_collapse else R.string.wheel_expand)
    Box(contentAlignment = Alignment.Center) {
        Box(
            Modifier.size(196.dp).clip(CircleShape).pointerInput(saved) {
                val radius = size.width / 2f
                val origin = Offset(radius, radius)
                val hub = 32.dp.toPx()
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (!expanded && (down.position - origin).getDistance() > hub) return@awaitEachGesture
                    down.consume()
                    tracking = true
                    var moved = false
                    try {
                        var change = down
                        while (true) {
                            val delta = change.position - origin
                            if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                            val next = wheelChoice(delta, radius)?.takeUnless { saved && it == Tool.Save }
                            if (next != active && next != null) haptics.tick()
                            active = next
                            change.consume()
                            if (!change.pressed) {
                                if (next != null) onSelect(next)
                                else if (!moved && delta.getDistance() < hub) expanded = !expanded
                                break
                            }
                            change = awaitPointerEvent().changes.singleOrNull() ?: break
                            if (change.isConsumed || change.id != down.id) break
                        }
                    } finally {
                        active = null
                        tracking = false
                    }
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            // Keep the sectors measured so the first drag only needs to reveal one layer.
            Box(
                Modifier.size(196.dp).graphicsLayer {
                    alpha = reveal
                    val scale = if (reduceMotion) 1f else 0.78f + 0.22f * reveal
                    scaleX = scale
                    scaleY = scale
                }.background(surface, CircleShape)
                    .then(if (open) Modifier else Modifier.clearAndSetSemantics {}),
                contentAlignment = Alignment.Center,
            ) {
                Tool.entries.forEach { tool ->
                    val angle = Math.toRadians(tool.ordinal * 90.0 - 90)
                    val done = saved && tool == Tool.Save
                    val selected = active == tool
                    val scale = if (selected && !reduceMotion) 1.1f else 1f
                    val label = stringResource(if (done) R.string.review_saved_check else tool.label)
                    Box(
                        Modifier.offset((66 * cos(angle)).dp, (66 * sin(angle)).dp).size(56.dp)
                            .graphicsLayer { scaleX = scale; scaleY = scale }
                            .background(colors.primary.copy(alpha = if (selected) 1f else 0f), CircleShape)
                            .semantics {
                                role = Role.Button
                                contentDescription = label
                                if (done) disabled() else onClick { onSelect(tool); true }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (done) Icons.Rounded.DownloadDone else tool.icon, null,
                            tint = when {
                                done -> colors.onSurface.copy(alpha = 0.45f)
                                selected -> colors.onPrimary
                                else -> colors.onSurface
                            },
                        )
                    }
                }
            }
            Box(
                Modifier.size(64.dp).graphicsLayer { scaleX = press; scaleY = press }.background(colors.primary, MaterialShapes.Cookie12Sided.toShape()).semantics {
                    role = Role.Button
                    contentDescription = toggle
                    onClick { expanded = !expanded; true }
                },
                contentAlignment = Alignment.Center,
            ) {
                val choice = active
                if (choice == null) {
                    Icon(Icons.Rounded.Tune, null, tint = colors.onPrimary)
                } else {
                    Text(
                        stringResource(choice.title), style = MaterialTheme.typography.labelMedium,
                        color = colors.onPrimary, maxLines = 1,
                    )
                }
            }
        }
        // Both shortcuts yield their space to the wheel without moving its center.
        Row(
            Modifier.layout { measurable, constraints ->
                val shortcuts = measurable.measure(constraints)
                layout(shortcuts.width, shortcuts.height) {
                    if (!open) shortcuts.place(0, 0)
                }
            },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            IconButton(
                onClick = { select(Tool.Save) },
                enabled = !saved,
                modifier = Modifier.size(64.dp).background(surface, CircleShape),
            ) {
                Icon(
                    if (saved) Icons.Rounded.DownloadDone else Tool.Save.icon,
                    stringResource(if (saved) R.string.review_saved_check else Tool.Save.label),
                    tint = colors.onSurface.copy(alpha = if (saved) 0.5f else 1f),
                )
            }
            Spacer(Modifier.width(64.dp))
            sendButton()
        }
    }
}

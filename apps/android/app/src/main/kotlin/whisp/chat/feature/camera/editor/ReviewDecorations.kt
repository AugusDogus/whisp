package whisp.chat.feature.camera.editor

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateRotation
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.toSize
import whisp.chat.R
import whisp.chat.feature.camera.CameraActions
import whisp.chat.feature.camera.CaptureStage
import whisp.chat.ui.components.rememberWhispHaptics

private sealed interface Layer {
    val anchor: Anchor
    fun preview(review: CaptureStage.Review, next: Anchor): CaptureStage.Review
    fun commit(actions: CameraActions, review: CaptureStage.Review, next: Anchor)

    data class Words(val id: Int, val style: LetterStyle) : Layer {
        override val anchor get() = style.anchor

        override fun preview(review: CaptureStage.Review, next: Anchor) =
            review.copy(captions = review.captions.style(id, style.copy(anchor = next)))

        override fun commit(actions: CameraActions, review: CaptureStage.Review, next: Anchor) =
            actions.captions.onStyle(id, style.copy(anchor = next))
    }

    data class Emote(val index: Int, val emote: BitmapEmote) : Layer {
        override val anchor get() = emote.anchor

        private fun changed(review: CaptureStage.Review, next: Anchor) =
            review.markup.marks.toMutableList().apply { set(index, emote.copy(anchor = next)) }

        override fun preview(review: CaptureStage.Review, next: Anchor) =
            review.copy(markup = review.markup.copy(marks = changed(review, next)))

        override fun commit(actions: CameraActions, review: CaptureStage.Review, next: Anchor) =
            actions.onMarkup(review.media, review.markup.edit(changed(review, next)))
    }
}

private fun CaptureStage.Review.hit(position: Offset, size: Size): Layer? {
    for (caption in captions.items.asReversed()) {
        val style = caption.style as? LetterStyle ?: continue
        if (style.prepare(caption.text.trim(), size).touches(position)) return Layer.Words(caption.id, style)
    }
    for (i in markup.marks.indices.reversed()) {
        val emote = markup.marks[i] as? BitmapEmote ?: continue
        if (emote.prepare(size).touches(position)) return Layer.Emote(i, emote)
    }
    return null
}

/** Take a gesture only when it targets a decoration. Background taps still use the inline text editor. */
@Composable
internal fun BoxScope.ReviewDecorations(
    review: CaptureStage.Review,
    actions: CameraActions,
    trash: EmoteTrash,
    enabled: Boolean,
    content: @Composable BoxScope.(CaptureStage.Review) -> Unit,
) {
    var preview by remember { mutableStateOf<CaptureStage.Review?>(null) }
    var remove by remember { mutableStateOf<Int?>(null) }
    val latest by rememberUpdatedState(actions)
    val haptics = rememberWhispHaptics()
    fun deleteEmote(index: Int) {
        val marks = review.markup.marks.filterIndexed { i, _ -> i != index }
        latest.onMarkup(review.media, review.markup.edit(marks))
    }
    val delete = stringResource(R.string.markup_delete_emote)
    val emotes = review.markup.marks.indices.filter { review.markup.marks[it] is BitmapEmote }
    for (index in emotes) {
        val upgrade = (review.markup.marks[index] as? BitmapEmote)?.upgrade ?: continue
        key(upgrade) { LaunchedEffect(upgrade) { upgrade.resolve() } }
    }
    val accessibility = if (!enabled) emptyList() else emotes.mapIndexed { n, index ->
        val label = stringResource(R.string.markup_emote_actions, n + 1)
        CustomAccessibilityAction("$delete ($label)") { remove = index; true }
    }
    val interactive = enabled && (emotes.isNotEmpty() || review.captions.items.any { it.style != null })
    Box(
        Modifier.fillMaxSize()
            .onGloballyPositioned(trash::placeCanvas)
            .semantics { if (accessibility.isNotEmpty()) customActions = accessibility }
            .pointerInput(interactive, review.markup, review.captions) {
                if (!interactive) return@pointerInput
                awaitEachGesture {
                    val down = awaitFirstDown(pass = PointerEventPass.Initial)
                    val bounds = size.toSize()
                    var layer = review.hit(down.position, bounds)
                    if (layer != null) down.consume()
                    var changed = false
                    var resumeAt: Offset? = null
                    var pan = Offset.Zero
                    var scale = 1f
                    var rotation = 0f
                    var transformed: Anchor? = null
                    try {
                        do {
                            val event = awaitPointerEvent(PointerEventPass.Initial)
                            // Compose delivers cancellation as an already-consumed up.
                            if (event.changes.any { it.isConsumed }) return@awaitEachGesture
                            val pressed = event.changes.filter { it.pressed }
                            val pinch = pressed.size >= 2
                            if (pinch) {
                                if (!changed || layer == null) {
                                    // The first finger may touch a neighbor. Prefer the midpoint
                                    // when the pinch starts, but keep an established drag locked.
                                    val center = pressed.fold(Offset.Zero) { sum, pointer -> sum + pointer.position } / pressed.size.toFloat()
                                    layer = review.hit(center, bounds) ?: layer
                                }
                                resumeAt = null
                                trash.phase = EmoteTrash.Phase.Hidden
                            }
                            val target = layer ?: continue
                            event.changes.forEach { it.consume() }
                            // Rebase on the remaining finger. A lift alone must never arm trash.
                            if (!pinch && event.changes.size > 1) {
                                resumeAt = pressed.singleOrNull()?.position
                                continue
                            }
                            val resume = resumeAt
                            if (resume != null) {
                                val finger = pressed.singleOrNull() ?: continue
                                if ((finger.position - resume).getDistance() <= viewConfiguration.touchSlop) continue
                                resumeAt = null
                                pan += finger.previousPosition - resume
                            }
                            pan += event.calculatePan()
                            scale *= event.calculateZoom()
                            if (pinch) rotation += event.calculateRotation()
                            if (changed || pinch || pan.getDistance() > viewConfiguration.touchSlop) {
                                changed = true
                                val fraction = Offset(pan.x / bounds.width, pan.y / bounds.height)
                                val next = when (target) {
                                    is Layer.Emote -> target.emote.moved(fraction, scale, bounds, rotation)
                                    is Layer.Words -> target.anchor.transformed(fraction, scale, rotation)
                                }
                                transformed = next
                                val shown = if (target is Layer.Emote && !pinch) {
                                    val before = trash.phase
                                    val attracted = trash.preview(event.changes.first().position, next, bounds, density)
                                    if (before != trash.phase && trash.phase == EmoteTrash.Phase.Snapped) haptics.threshold()
                                    attracted
                                } else next
                                preview = target.preview(review, shown)
                            }
                        } while (event.changes.any { it.pressed })
                        val target = layer ?: return@awaitEachGesture
                        val next = transformed
                        when {
                            target is Layer.Emote && trash.phase == EmoteTrash.Phase.Snapped -> deleteEmote(target.index)
                            next != null -> target.commit(latest, review, next)
                            target is Layer.Words -> latest.captions.onEdit(target.id)
                            target is Layer.Emote -> remove = target.index
                        }
                    } finally {
                        trash.phase = EmoteTrash.Phase.Hidden
                        preview = null
                    }
                }
            },
    ) {
        content(preview ?: review)
        trash.Target()
    }
    remove?.let { index ->
        AlertDialog(
            onDismissRequest = { remove = null },
            title = { Text(stringResource(R.string.markup_delete_emote_title)) },
            confirmButton = {
                TextButton(onClick = {
                    deleteEmote(index)
                    remove = null
                }) { Text(delete) }
            },
            dismissButton = { TextButton(onClick = { remove = null }) { Text(stringResource(android.R.string.cancel)) } },
        )
    }
}

package whisp.chat.feature.camera

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.toSize
import whisp.chat.R
import kotlin.math.ceil

/** The drawing layer never moves the underlying review frame. */
@Composable
internal fun BoxScope.MarkupCanvas(
    markup: Markup,
    editing: Boolean,
    onChange: (Markup) -> Unit,
    onDone: () -> Unit,
    media: @Composable () -> Unit,
    captions: @Composable () -> Unit,
) {
    var brush by remember { mutableStateOf(InkBrush()) }
    var erasing by remember { mutableStateOf(false) }
    var gesture by remember(editing) { mutableStateOf<MarkupGesture?>(null) }
    val latestChange by rememberUpdatedState(onChange)
    var elapsed by remember { mutableLongStateOf(0L) }
    val prepared = remember { PreparedMarks() }
    if (markup.marks.any { it.durationMs > 0 }) {
        LaunchedEffect(Unit) {
            val start = withFrameMillis { it } - elapsed
            while (true) {
                withFrameMillis { now -> if (now - start - elapsed >= 30) elapsed = now - start }
            }
        }
    }
    Box(Modifier.fillMaxSize().clipToBounds()) {
        media()
        // Completed marks live on their own cached layer so live drawing never redraws them.
        Box(
            Modifier.fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Auto }
                .drawWithCache {
                    val base = gesture?.remaining ?: markup.marks
                    // Marks are immutable: a gesture's start and end only look them up.
                    prepared.keep(markup.marks)
                    val paths = base.map { prepared[it, size] }
                    onDrawBehind {
                        val canvas = drawContext.canvas.nativeCanvas
                        paths.forEach { it.drawAt(canvas, elapsed) }
                    }
                },
        )
        // Active in-progress stroke drawn incrementally in O(1) per touch sample.
        Box(
            Modifier.fillMaxSize().drawBehind {
                val active = gesture ?: return@drawBehind
                val _version = active.draftVersion
                active.drawDraft(drawContext.canvas.nativeCanvas, size)
            },
        )
        // Hide the band's edit and drag actions while the drawing layer owns touch.
        Box(if (editing) Modifier.clearAndSetSemantics {} else Modifier) { captions() }
    }
    if (!editing) return

    BackHandler(onBack = onDone)
    val label = stringResource(R.string.markup_canvas)
    Box(
        Modifier.fillMaxSize()
            .semantics { contentDescription = label }
            .pointerInput(markup, brush, erasing) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val bounds = size.toSize()
                    val active = MarkupGesture(markup.marks, brush, erasing, bounds, down.position.normalized(bounds), prepared)
                    gesture = active
                    try {
                        do {
                            val event = awaitPointerEvent()
                            if (event.changes.count { it.pressed } >= 2) {
                                // Cancel the tentative stroke, even when just one finger remains.
                                gesture = null
                            } else if (gesture != null) {
                                val position = event.changes.first().position
                                active.move(position.normalized(bounds))
                            }
                            event.changes.forEach { it.consume() }
                        } while (event.changes.any { it.pressed })
                        if (gesture != null) latestChange(markup.edit(active.finish()))
                    } finally {
                        gesture = null
                    }
                }
            },
    )
    MarkupControls(
        markup = markup,
        brush = brush,
        erasing = erasing,
        onBrush = { brush = it; erasing = false },
        onErase = { erasing = true },
        onChange = onChange,
        onDone = onDone,
    )
}

private fun Offset.normalized(size: Size) =
    Offset((x / size.width).coerceIn(0f, 1f), (y / size.height).coerceIn(0f, 1f))

/** A drag can be abandoned without leaving an undo step or deleting anything. */
private class MarkupGesture(
    private val original: List<Mark>,
    private val brush: InkBrush,
    private val erasing: Boolean,
    private val size: Size,
    private val start: Offset,
    prepared: PreparedMarks,
) {
    private val freehand = brush.tool == InkTool.Pen || brush.tool == InkTool.Highlighter
    private val points = ArrayList<Offset>(32).apply { add(start) }
    private val incremental = if (!erasing && freehand) IncrementalFreehandInk(brush, size, start) else null
    private val hits = if (erasing) original.map { prepared[it, size] } else emptyList()
    private val removed = mutableSetOf<Int>()

    var remaining by mutableStateOf(original)
        private set

    var draftVersion by mutableIntStateOf(0)
        private set

    val draft: Mark?
        get() = if (erasing) null else Ink(brush, points.toList())

    fun drawDraft(canvas: android.graphics.Canvas, drawSize: Size) {
        if (erasing) return
        val inc = incremental
        if (inc != null && drawSize == size) {
            inc.draw(canvas)
        } else {
            draft?.prepare(drawSize)?.draw(canvas)
        }
    }

    fun move(point: Offset) {
        val last = points.last()
        if (erasing) {
            // Sample between touch events too so a fast swipe won't skip narrow lines.
            val count = ceil((point - last).pixels().getDistance() / (size.width * 0.02f)).toInt().coerceAtLeast(1)
            val before = removed.size
            for (step in 1..count) {
                val at = (last + (point - last) * (step.toFloat() / count)).pixels()
                hits.forEachIndexed { index, mark -> if (original[index] is Ink && index !in removed && mark.touches(at)) removed += index }
            }
            if (removed.size != before) remaining = original.filterIndexed { i, _ -> i !in removed }
        }
        if (point == last) return
        if (points.size == 1 || (freehand && !erasing)) {
            points.add(point)
            incremental?.append(point)
        } else {
            points[1] = point
        }
        if (!erasing) draftVersion++
    }

    fun finish(): List<Mark> {
        if (!erasing && !freehand && points.last() == start) return original
        val mark = draft ?: return remaining
        return remaining + mark
    }

    private fun Offset.pixels() = Offset(x * size.width, y * size.height)
}

/**
 * Prepared paths of the current marks at the canvas size, shared by drawing and
 * erasing on the main thread, so a gesture never re-prepares marks it does not
 * change. Exports prepare their own (see [PreparedMark]).
 */
internal class PreparedMarks {
    private var size: Size? = null
    private val cache = java.util.IdentityHashMap<Mark, PreparedMark>()

    operator fun get(mark: Mark, size: Size): PreparedMark {
        if (size != this.size) {
            cache.clear()
            this.size = size
        }
        return cache.getOrPut(mark) { mark.prepare(size) }
    }

    /** Forgets marks no longer in [marks]; undo and redo prepare them again. */
    fun keep(marks: List<Mark>) {
        if (cache.size <= marks.size) return
        val current = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Mark, Boolean>()).apply { addAll(marks) }
        cache.keys.retainAll(current)
    }
}

package whisp.chat.feature.camera

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Region
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

/** Immutable snapshots share the marks themselves. One gesture is one undo. */
data class Markup(
    val marks: List<Mark> = emptyList(),
    private val past: List<List<Mark>> = emptyList(),
    private val future: List<List<Mark>> = emptyList(),
) {
    val canUndo get() = past.isNotEmpty()
    val canRedo get() = future.isNotEmpty()

    fun edit(next: List<Mark>): Markup =
        if (marks == next) this else Markup(next, (past + listOf(marks)).takeLast(60))

    fun undo(): Markup = if (!canUndo) this else Markup(past.last(), past.dropLast(1), future + listOf(marks))

    fun redo(): Markup = if (!canRedo) this else Markup(future.last(), past + listOf(marks), future.dropLast(1))
}

/** Geometry lives in fractions of the visible capture, independent of editing zoom or export size. */
interface Mark {
    val durationMs: Long get() = 0
    fun prepare(size: Size): PreparedMark
}

/**
 * Each size gets its own path and paint, never shared between display and export threads.
 * [bounds] holds every pixel the mark may paint, or null when it may paint anywhere.
 */
class PreparedMark(
    val draw: (Canvas) -> Unit,
    val touches: (Offset) -> Boolean,
    val drawAt: (Canvas, Long) -> Unit = { canvas, _ -> draw(canvas) },
    val bounds: RectF? = null,
)

enum class InkTool { Pen, Highlighter, Arrow, Rectangle, Ellipse }

enum class InkWidth(val units: Float) { Thin(2f), Medium(5f), Thick(10f) }

data class InkBrush(val tool: InkTool = InkTool.Pen, val color: Color = Color.White, val width: InkWidth = InkWidth.Medium)

data class Ink(val brush: InkBrush, val points: List<Offset>) : Mark {
    init {
        require(points.isNotEmpty())
    }

    override fun prepare(size: Size): PreparedMark {
        val thickness = brush.width.units * size.width / 390f
        val highlighter = brush.tool == InkTool.Highlighter
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = brush.color.toArgb()
            if (highlighter) alpha = 102
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            strokeWidth = if (highlighter) thickness * 3f else thickness
        }
        val path = path(size, thickness)
        // Hit the painted edge (including arrowheads), not the empty area inside a shape.
        val hitRegion by lazy(LazyThreadSafetyMode.NONE) {
            val outline = Path()
            val hitPaint = Paint(paint).apply { strokeWidth += size.width * 0.05f }
            hitPaint.getFillPath(path, outline)
            // Rasterize only the outline's own bounds (within the canvas), not the whole screen.
            val bounds = RectF().also { outline.computeBounds(it, true) }
            val clip = Region(
                floor(bounds.left).toInt().coerceAtLeast(0),
                floor(bounds.top).toInt().coerceAtLeast(0),
                ceil(bounds.right).toInt().coerceAtMost(size.width.roundToInt()),
                ceil(bounds.bottom).toInt().coerceAtMost(size.height.roundToInt()),
            )
            Region().apply { setPath(outline, clip) }
        }
        val reach = paint.strokeWidth / 2f + 1f
        return PreparedMark(
            draw = { canvas -> canvas.drawPath(path, paint) },
            touches = { point -> hitRegion.contains(point.x.toInt(), point.y.toInt()) },
            bounds = RectF().also { path.computeBounds(it, true) }.apply { inset(-reach, -reach) },
        )
    }

    private fun path(size: Size, thickness: Float) = Path().apply {
        val w = size.width
        val h = size.height
        val first = points.first()
        val last = points.last()
        val fromX = first.x * w
        val fromY = first.y * h
        val toX = last.x * w
        val toY = last.y * h
        moveTo(fromX, fromY)
        when (brush.tool) {
            InkTool.Pen, InkTool.Highlighter -> {
                var prevX = fromX
                var prevY = fromY
                for (i in 1 until points.size) {
                    val p = points[i]
                    val curX = p.x * w
                    val curY = p.y * h
                    quadTo(prevX, prevY, (prevX + curX) * 0.5f, (prevY + curY) * 0.5f)
                    prevX = curX
                    prevY = curY
                }
                // A round cap on a tiny line gives a single tap its dot.
                lineTo(if (points.size == 1) toX + 0.01f else toX, toY)
            }
            InkTool.Arrow -> {
                val left = minOf(fromX, toX)
                val top = minOf(fromY, toY)
                val right = maxOf(fromX, toX)
                val bottom = maxOf(fromY, toY)
                lineTo(toX, toY)
                val dx = fromX - toX
                val dy = fromY - toY
                val length = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                if (length > 0f && (right - left >= 0f || bottom - top >= 0f)) {
                    val scale = min(length * 0.45f, thickness * 4f) / length
                    val headX = dx * scale
                    val headY = dy * scale
                    val wingX = -headY * 0.64f
                    val wingY = headX * 0.64f
                    val baseX = toX + headX
                    val baseY = toY + headY
                    moveTo(baseX + wingX, baseY + wingY)
                    lineTo(toX, toY)
                    lineTo(baseX - wingX, baseY - wingY)
                }
            }
            InkTool.Rectangle -> addRect(minOf(fromX, toX), minOf(fromY, toY), maxOf(fromX, toX), maxOf(fromY, toY), Path.Direction.CW)
            InkTool.Ellipse -> addOval(minOf(fromX, toX), minOf(fromY, toY), maxOf(fromX, toX), maxOf(fromY, toY), Path.Direction.CW)
        }
    }
}

/**
 * Incrementally builds a freehand stroke's [Path] and reuses one [Paint] across every touch sample
 * so live drawing never re-walks prior points or clones the path for opaque pen strokes.
 */
internal class IncrementalFreehandInk(
    brush: InkBrush,
    private val size: Size,
    start: Offset,
) {
    private val highlighter = brush.tool == InkTool.Highlighter
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        val thickness = brush.width.units * size.width / 390f
        color = brush.color.toArgb()
        if (highlighter) alpha = 102
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        strokeCap = Paint.Cap.ROUND
        strokeWidth = if (highlighter) thickness * 3f else thickness
    }
    private val path = Path()
    private val scratchPath = if (highlighter) Path() else null
    private var lastX = start.x * size.width
    private var lastY = start.y * size.height
    private var lastMidX = lastX
    private var lastMidY = lastY
    private var count = 1

    init {
        path.moveTo(lastX, lastY)
    }

    fun append(point: Offset) {
        val curX = point.x * size.width
        val curY = point.y * size.height
        val midX = (lastX + curX) * 0.5f
        val midY = (lastY + curY) * 0.5f
        path.quadTo(lastX, lastY, midX, midY)
        lastX = curX
        lastY = curY
        lastMidX = midX
        lastMidY = midY
        count++
    }

    fun draw(canvas: Canvas) {
        if (scratchPath != null) {
            // Highlighter is translucent: draw as one path so the tip never double-blends.
            scratchPath.set(path)
            scratchPath.lineTo(if (count == 1) lastX + 0.01f else lastX, lastY)
            canvas.drawPath(scratchPath, paint)
        } else if (count == 1) {
            canvas.drawLine(lastX, lastY, lastX + 0.01f, lastY, paint)
        } else {
            // Opaque pen: draw the incremental path directly (zero Path.set copy) plus the 1-segment tip.
            canvas.drawPath(path, paint)
            canvas.drawLine(lastMidX, lastMidY, lastX, lastY, paint)
        }
    }
}

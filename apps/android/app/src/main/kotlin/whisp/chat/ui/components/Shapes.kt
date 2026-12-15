package whisp.chat.ui.components

import androidx.compose.material3.toPath
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.Matrix
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-wide cache for immutable [Morph] pairs so scrolling 100+ avatars never
 * re-runs polygon vertex matching or allocates duplicate cubics lists.
 */
internal object CachedShapes {
    private val morphs = ConcurrentHashMap<Pair<RoundedPolygon, RoundedPolygon>, Morph>()

    fun morph(start: RoundedPolygon, end: RoundedPolygon): Morph =
        morphs.getOrPut(start to end) { Morph(start, end) }
}

/**
 * A [Shape] at [progress] along [morph] between two normalized `MaterialShapes`,
 * scaled to the component and centered. Create a new instance per frame; the
 * morph itself is the expensive part and should be remembered.
 */
class MorphShape(
    private val morph: Morph,
    private val progress: Float,
    private val startAngle: Int = 0,
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val path = morph.toPath(progress = progress, path = Path(), startAngle = startAngle)
        val matrix = scratchMatrix.get() ?: Matrix().also(scratchMatrix::set)
        matrix.reset()
        matrix.scale(x = size.width, y = size.height)
        path.transform(matrix)
        path.translate(size.center - path.getBounds().center)
        return Outline.Generic(path)
    }

    private companion object {
        val scratchMatrix = ThreadLocal<Matrix>()
    }
}

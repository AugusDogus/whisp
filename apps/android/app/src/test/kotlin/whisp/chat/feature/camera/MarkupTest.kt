package whisp.chat.feature.camera

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test

class MarkupTest {
    @Test
    fun undoAndRedoRestoreAWholeGestureAndEditingClearsRedo() {
        val dot = Ink(InkBrush(), listOf(Offset(0.3f, 0.1f)))
        val stroke = dot.copy(points = listOf(Offset.Zero, Offset(1f, 1f)))
        val drawn = Markup().edit(listOf(dot)).edit(listOf(dot, stroke))
        val erased = drawn.edit(emptyList())
        assertEquals(drawn.marks, erased.undo().marks)
        assertEquals(erased, erased.undo().redo())
        assertSame(erased, erased.edit(emptyList()))
        assertFalse(erased.undo().edit(listOf(stroke)).canRedo)
        assertFalse(drawn.undo().undo().canUndo)
    }

    @Test
    fun preparedMarksAreReusedAcrossGesturesUntilTheSizeOrMarksChange() {
        var prepares = 0
        class Counted : Mark {
            override fun prepare(size: Size): PreparedMark {
                prepares++
                return PreparedMark(draw = {}, touches = { false })
            }
        }
        val a = Counted()
        val b = Counted()
        val cache = PreparedMarks()
        val size = Size(400f, 800f)
        val first = cache[a, size]
        cache[b, size]
        // A second gesture, or an erase hit test, looks the same marks up.
        assertSame(first, cache[a, size])
        cache[b, size]
        assertEquals(2, prepares)
        // A new canvas size prepares again.
        assertNotSame(first, cache[a, Size(200f, 400f)])
        assertEquals(3, prepares)
        // Marks removed from the markup are forgotten, and prepared again if they return.
        cache[b, Size(200f, 400f)]
        cache.keep(listOf(b))
        cache[a, Size(200f, 400f)]
        assertEquals(5, prepares)
    }
}

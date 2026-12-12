package whisp.chat.feature.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CaptionsTest {
    @Test
    fun `captions are added where tapped, each typed in turn`() {
        val captions = Captions()
            .add(0.3f).let { it.setText(it.editingId ?: error("editing"), "top") }
            .add(0.75f).let { it.setText(it.editingId ?: error("editing"), "bottom") }
            .finishEditing()

        assertEquals(listOf(Caption(1, "top", 0.3f), Caption(2, "bottom", 0.75f)), captions.burned)
        assertNull(captions.editingId)
    }

    @Test
    fun `a caption left blank is removed when editing stops`() {
        val captions = Captions().add(0.3f).let { it.setText(1, "keep") }.add(0.6f).finishEditing()

        assertEquals(listOf(Caption(1, "keep", 0.3f)), captions.items)
    }

    @Test
    fun `editing another caption finishes the current one`() {
        val captions = Captions().add(0.3f).let { it.setText(1, "one") }.add(0.6f).edit(1)

        assertEquals(1, captions.editingId)
        assertEquals(listOf(1), captions.items.map { it.id })
    }

    @Test
    fun `captions move anywhere inside the frame and keep at most 280 characters`() {
        val captions = Captions().add(0.5f).move(1, 1.4f).setText(1, "x".repeat(400))

        assertEquals(1f, captions.items.single().position)
        assertEquals(280, captions.items.single().text.length)
    }

    @Test
    fun `the caption button picks a spot no other caption takes`() {
        val first = Captions().add().setText(1, "a")
        val second = first.add()

        assertEquals(0.62f, first.items.single().position)
        assertTrue(second.items.last().position != 0.62f)
    }
}

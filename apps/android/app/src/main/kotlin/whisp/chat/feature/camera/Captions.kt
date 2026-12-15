package whisp.chat.feature.camera

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.text.TextStyle
import kotlin.math.abs

/** Optional custom lettering. Plain bands stay available on every build. */
interface CaptionStyle {
    val position: Float
    val editorStyle: TextStyle
    fun prepare(text: String, size: Size): PreparedMark
}

/**
 * One caption band. [position] is its vertical center as a fraction of the visible
 * height (0 top, 1 bottom).
 */
data class Caption(val id: Int, val text: String, val position: Float, val style: CaptionStyle? = null)

/**
 * The review's captions, like Expo's caption editor: any number of full-width
 * bands, each placed anywhere vertically. [editingId] is the band being typed in.
 * [viewportAspect] is the review screen's width / height. Export requires
 * this value even without captions. It is null until the review has laid out.
 * Ids are never reused, so a late gesture on a removed caption changes nothing.
 */
data class Captions(
    val items: List<Caption> = emptyList(),
    val editingId: Int? = null,
    val viewportAspect: Float? = null,
    val nextId: Int = 1,
) {
    /** The captions burned into the media; blank ones are dropped. */
    val burned: List<Caption> get() = items.filter { it.text.isNotBlank() }

    val isEmpty: Boolean get() = burned.isEmpty()

    /** Starts a caption at [position] (a free default spot when null) and edits it. */
    fun add(position: Float? = null): Captions {
        val done = finishEditing()
        val at = position ?: done.freeSpot()
        return done.copy(
            items = done.items + Caption(nextId, "", at.coerceIn(0f, 1f)),
            editingId = nextId,
            nextId = nextId + 1,
        )
    }

    /** Edits caption [id], finishing the one being typed first. */
    fun edit(id: Int): Captions {
        val done = finishEditing()
        return if (done.items.any { it.id == id }) done.copy(editingId = id) else done
    }

    fun setText(id: Int, text: String): Captions = update(id) { it.copy(text = text.take(MAX_LENGTH)) }

    fun style(id: Int, style: CaptionStyle?) = update(id) {
        it.copy(style = style, position = style?.position ?: it.position)
    }

    fun move(id: Int, position: Float): Captions = update(id) { it.copy(position = position.coerceIn(0f, 1f)) }

    /** Stops editing; a caption left blank is removed, as in Expo. */
    fun finishEditing(): Captions = copy(items = burned, editingId = null)

    private fun update(id: Int, transform: (Caption) -> Caption): Captions =
        copy(items = items.map { if (it.id == id) transform(it) else it })

    private fun freeSpot(): Float =
        SPOTS.firstOrNull { spot -> items.none { abs(it.position - spot) < MIN_GAP } } ?: SPOTS.first()

    companion object {
        /** Expo's caption `maxLength`. */
        const val MAX_LENGTH = 280

        /** Where the caption button puts new captions, in order, skipping taken spots. */
        private val SPOTS = listOf(0.62f, 0.38f, 0.8f, 0.2f, 0.5f)

        private const val MIN_GAP = 0.08f
    }
}

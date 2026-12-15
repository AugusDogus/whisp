package whisp.chat.feature.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import whisp.chat.R
import whisp.chat.media.CaptionBand
import kotlin.math.roundToInt

/** What the caption editor can ask for; positions are fractions of the visible height. */
data class CaptionActions(
    val onAdd: (Float?) -> Unit = {},
    val onEdit: (Int) -> Unit = {},
    val onText: (Int, String) -> Unit = { _, _ -> },
    val onStyle: (Int, CaptionStyle?) -> Unit = { _, _ -> },
    val onMove: (Int, Float) -> Unit = { _, _ -> },
    val onDone: () -> Unit = {},
)

/**
 * The captions over the review, like Expo's caption editor: tap the media to add
 * a caption there (or to finish the one being typed), tap a caption to edit it,
 * drag one to move it. Bands use [CaptionBand]'s proportions so the preview
 * matches what is burned into the media.
 */
@Composable
fun CaptionOverlay(captions: Captions, actions: CaptionActions, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier.fillMaxSize()) {
        val widthPx = constraints.maxWidth.toFloat()
        val heightPx = constraints.maxHeight.toFloat()
        val editing by rememberUpdatedState(captions.editingId)
        val current by rememberUpdatedState(actions)
        Box(
            Modifier
                .fillMaxSize()
                .pointerInput(heightPx) {
                    detectTapGestures { tap ->
                        if (editing != null) current.onDone() else current.onAdd(tap.y / heightPx)
                    }
                },
        )
        captions.items.forEach { caption ->
            key(caption.id) {
                val custom = caption.style
                if (custom != null && caption.id != captions.editingId) {
                    val description = stringResource(R.string.caption_description, caption.text)
                    val editLabel = stringResource(R.string.caption_edit)
                    val text = caption.text.trim()
                    // Lay the text out again only when it or its style changes, not when
                    // another caption or a sticker is dragged.
                    val drawing = remember(custom, text) {
                        Modifier.drawWithCache {
                            val mark = custom.prepare(text, size)
                            onDrawBehind { mark.draw(drawContext.canvas.nativeCanvas) }
                        }
                    }
                    Box(
                        Modifier.fillMaxSize()
                            .then(drawing)
                            .semantics {
                                contentDescription = description
                                onClick(editLabel) { actions.onEdit(caption.id); true }
                            },
                    )
                } else CaptionBandEditor(
                    caption = caption,
                    editing = caption.id == captions.editingId,
                    othersEditing = captions.editingId != null && caption.id != captions.editingId,
                    widthPx = widthPx,
                    heightPx = heightPx,
                    actions = actions,
                )
            }
        }
    }
}

@Composable
private fun CaptionBandEditor(
    caption: Caption,
    editing: Boolean,
    othersEditing: Boolean,
    widthPx: Float,
    heightPx: Float,
    actions: CaptionActions,
) {
    val density = LocalDensity.current
    val textSize = with(density) { (widthPx * CaptionBand.TEXT_SIZE).toSp() }
    val padding = with(density) { (widthPx * CaptionBand.TEXT_SIZE * CaptionBand.PADDING).toDp() }
    val inset = with(density) { (widthPx * CaptionBand.INSET).toDp() }
    var bandHeight by remember { mutableIntStateOf(0) }
    val current by rememberUpdatedState(caption)
    val center = CaptionBand.clampedCenter(caption.position, bandHeight.toFloat(), heightPx)
    val drag = rememberDraggableState { delta ->
        // Stay where the band is drawn, so dragging back from an edge responds at once.
        val half = bandHeight / 2f
        val from = CaptionBand.clampedCenter(current.position, bandHeight.toFloat(), heightPx)
        val next = (from + delta).coerceIn(half, (heightPx - half).coerceAtLeast(half))
        actions.onMove(current.id, next / heightPx)
    }
    val editLabel = stringResource(R.string.caption_edit)
    val description = stringResource(R.string.caption_description, caption.text)
    val onTap = { if (othersEditing) actions.onDone() else actions.onEdit(caption.id) }
    Box(
        modifier = Modifier
            .offset { IntOffset(0, (center - bandHeight / 2f).roundToInt()) }
            .fillMaxWidth()
            .onSizeChanged { bandHeight = it.height }
            .background(Color.Black.copy(alpha = CaptionBand.BAND_ALPHA))
            .draggable(drag, Orientation.Vertical, enabled = !editing && !othersEditing)
            .then(
                if (editing) {
                    Modifier
                } else {
                    Modifier
                        .clickable(onClickLabel = editLabel, onClick = onTap)
                        .semantics {
                            contentDescription = description
                            onClick(editLabel) { onTap(); true }
                        }
                },
            )
            .padding(horizontal = inset, vertical = padding),
        contentAlignment = Alignment.Center,
    ) {
        val style = caption.style?.editorStyle ?: TextStyle(
            color = Color.White,
            fontSize = textSize,
            fontWeight = FontWeight.Normal,
            textAlign = TextAlign.Center,
        )
        if (editing) {
            val focus = remember { FocusRequester() }
            LaunchedEffect(Unit) { focus.requestFocus() }
            // Editing an existing caption continues where it ends: the cursor starts at the end.
            var field by remember { mutableStateOf(TextFieldValue(caption.text, TextRange(caption.text.length))) }
            BasicTextField(
                value = field,
                onValueChange = { next ->
                    // The field owns its text while editing (the model only stores it), so
                    // typing never waits a frame for the model and the cursor never jumps.
                    val text = next.text.replace('\n', ' ').take(Captions.MAX_LENGTH)
                    field = next.copy(text = text)
                    actions.onText(caption.id, text)
                },
                textStyle = style,
                cursorBrush = SolidColor(Color.White),
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { actions.onDone() }),
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(focus)
                    .semantics { contentDescription = editLabel },
            )
        } else {
            Text(caption.text, style = style, modifier = Modifier.fillMaxWidth())
        }
    }
}

package whisp.chat.feature.camera

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import whisp.chat.R
import whisp.chat.media.CaptionBand
import kotlin.math.roundToInt

/**
 * The caption band over the review, laid out with [CaptionBand]'s proportions so
 * the preview matches what is burned into the media. Tap to edit, drag to move.
 */
@Composable
fun CaptionOverlay(
    caption: Caption,
    /** The review viewport's width / height, recorded so the burn crops like it. */
    viewportAspect: Float,
    editing: Boolean,
    onCaptionChange: (Caption) -> Unit,
    onEdit: () -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (caption.isBlank && !editing) return
    BoxWithConstraints(modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val widthPx = with(density) { maxWidth.toPx() }
        val heightPx = with(density) { maxHeight.toPx() }
        val textSize = with(density) { (widthPx * CaptionBand.TEXT_SIZE).toSp() }
        val padding = with(density) { (widthPx * CaptionBand.TEXT_SIZE * CaptionBand.PADDING).toDp() }
        val inset = with(density) { (widthPx * CaptionBand.INSET).toDp() }
        var bandHeight by remember { mutableIntStateOf(0) }
        val current by rememberUpdatedState(caption)
        val center = CaptionBand.clampedCenter(caption.position, bandHeight.toFloat(), heightPx)
        val drag = rememberDraggableState { delta ->
            val next = ((current.position * heightPx) + delta) / heightPx
            onCaptionChange(current.copy(position = next.coerceIn(0f, 1f), viewportAspect = viewportAspect))
        }
        val editLabel = stringResource(R.string.caption_edit)
        val description = stringResource(R.string.caption_description, caption.text)
        Box(
            modifier = Modifier
                .offset { IntOffset(0, (center - bandHeight / 2f).roundToInt()) }
                .fillMaxWidth()
                .onSizeChanged { bandHeight = it.height }
                .background(Color.Black.copy(alpha = CaptionBand.BAND_ALPHA))
                .draggable(drag, Orientation.Vertical, enabled = !editing)
                .then(
                    if (editing) {
                        Modifier
                    } else {
                        Modifier
                            .clickable(onClickLabel = editLabel, onClick = onEdit)
                            .semantics {
                                contentDescription = description
                                onClick(editLabel) { onEdit(); true }
                            }
                    },
                )
                .padding(horizontal = inset, vertical = padding),
            contentAlignment = Alignment.Center,
        ) {
            val style = TextStyle(
                color = Color.White,
                fontSize = textSize,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
            )
            if (editing) {
                val focus = remember { FocusRequester() }
                LaunchedEffect(Unit) { focus.requestFocus() }
                BasicTextField(
                    value = caption.text,
                    onValueChange = {
                        onCaptionChange(caption.copy(text = it.replace('\n', ' '), viewportAspect = viewportAspect))
                    },
                    textStyle = style,
                    cursorBrush = SolidColor(Color.White),
                    keyboardOptions = KeyboardOptions(
                        capitalization = KeyboardCapitalization.Sentences,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(onDone = { onDone() }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus)
                        .semantics { contentDescription = editLabel },
                )
            } else {
                androidx.compose.material3.Text(caption.text, style = style, modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

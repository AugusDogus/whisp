package whisp.chat.dev

import android.content.Context
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import whisp.chat.feature.camera.CameraActions
import whisp.chat.feature.camera.Caption
import whisp.chat.feature.camera.CaptionActions
import whisp.chat.feature.camera.CaptureStage
import whisp.chat.feature.camera.GallerySave
import whisp.chat.feature.camera.Mark
import whisp.chat.feature.send.SendTarget

/** Text styles and stickers are only available in the debug app. */
internal fun prefetchStickersOnLaunch(context: Context) = Unit

@Composable
internal fun StickerButton(onAdd: (Mark) -> Unit) = Unit

@Composable
internal fun DeleteText(id: Int, actions: CaptionActions, modifier: Modifier) = Unit

@Composable
internal fun TextStyles(caption: Caption, actions: CaptionActions) = Unit

@Composable
internal fun BoxScope.ReviewDecorations(
    review: CaptureStage.Review,
    actions: CameraActions,
    enabled: Boolean,
    content: @Composable BoxScope.(CaptureStage.Review) -> Unit,
) = content(review)

@Composable
internal fun RadialReviewTools(
    arc: Boolean,
    expanded: Boolean,
    onToggle: () -> Unit,
    enabled: Boolean,
    gallerySave: GallerySave,
    onText: () -> Unit,
    onDraw: () -> Unit,
    onSticker: (Mark) -> Unit,
    onSave: () -> Unit,
    target: SendTarget?,
    onChoose: () -> Unit,
    onClear: () -> Unit,
    sendButton: @Composable () -> Unit,
) = Unit

@Composable
internal fun ReviewRecipient(
    target: SendTarget,
    enabled: Boolean,
    onChoose: () -> Unit,
    onClear: () -> Unit,
    modifier: Modifier,
    compact: Boolean = false,
) = Unit

package whisp.chat.feature.viewer

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Transition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.VideocamOff
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.flow.first
import whisp.chat.R
import whisp.chat.core.MediaKind
import whisp.chat.core.OpenedWhisp
import whisp.chat.data.UiError
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.ErrorPane
import whisp.chat.ui.components.LightSystemBarIcons
import whisp.chat.ui.components.StatusPane
import whisp.chat.ui.theme.WhispTheme
import java.io.File

@Composable
fun ViewerRoute(viewModel: ViewerViewModel, senderName: String?, onClosed: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LightSystemBarIcons()
    // Leaving the app ends the viewing: plaintext must not outlive the screen.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.close() }
    LaunchedEffect(state) { if (state == ViewerUiState.Closed) onClosed() }
    ViewerScreen(
        state = state,
        senderName = senderName ?: stringResource(R.string.inbox_unknown_sender),
        onDisplayed = viewModel::onDisplayed,
        onClose = viewModel::close,
        onRetry = viewModel::retry,
        screenTransition = LocalNavAnimatedContentScope.current.transition,
    )
}

@Composable
fun ViewerScreen(
    state: ViewerUiState,
    senderName: String,
    onDisplayed: () -> Unit,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    /** The navigation transition bringing this screen in, if any. */
    screenTransition: Transition<*>? = null,
    image: @Composable (File, onDisplayed: () -> Unit) -> Unit = { file, displayed ->
        DisplayedImage(file, stringResource(R.string.viewer_photo_from, senderName), displayed)
    },
) {
    // Dark regardless of theme: a viewer, like the camera, is about the photo.
    WhispTheme(darkTheme = true) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.viewer_close),
                    onClick = onClose,
                ),
        ) {
            val motion = MaterialTheme.motionScheme
            AnimatedContent(
                targetState = state,
                contentKey = { it::class },
                transitionSpec = { fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut() },
                label = "viewer",
            ) { current ->
                Box(Modifier.fillMaxSize()) {
                    when (current) {
                        ViewerUiState.Opening, ViewerUiState.Closed -> Opening()
                        is ViewerUiState.Showing -> {
                            val contentTransition = transition
                            var drawn by remember { mutableStateOf(false) }
                            if (drawn) {
                                LaunchedEffect(Unit) {
                                    // Acknowledging retires the whisp for good: wait until
                                    // it is fully faded and scaled in, not just decoded.
                                    snapshotFlow {
                                        contentTransition.isRunning || screenTransition?.isRunning == true
                                    }.first { running -> !running }
                                    awaitDrawnFrame()
                                    onDisplayed()
                                }
                            }
                            Showing(current.whisp, senderName, image, onDisplayed = { drawn = true })
                        }
                        is ViewerUiState.Failed -> ErrorPane(
                            title = stringResource(R.string.viewer_failed),
                            error = current.error,
                            onRetry = onRetry,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                }
            }
            FilledTonalIconButton(
                onClick = onClose,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.38f),
                    contentColor = Color.White,
                ),
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .safeDrawingPadding()
                    .padding(12.dp)
                    .size(48.dp),
            ) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.viewer_close))
            }
        }
    }
}

/** Waits until the frame composed now has been drawn (it has once the next one starts). */
private suspend fun awaitDrawnFrame() {
    withFrameNanos {}
    withFrameNanos {}
}

/**
 * Decodes [file] and calls [onDisplayed] once a frame containing it has been drawn,
 * not merely when decoding finished. Nothing is cached: the decrypted photo must not
 * outlive the screen in Coil's memory or disk cache.
 */
@Composable
private fun DisplayedImage(file: File, description: String, onDisplayed: () -> Unit) {
    var loaded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val request = remember(file) {
        ImageRequest.Builder(context)
            .data(file)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
    }
    AsyncImage(
        model = request,
        contentDescription = description,
        contentScale = ContentScale.Crop,
        onSuccess = { loaded = true },
        modifier = Modifier.fillMaxSize(),
    )
    if (loaded) {
        LaunchedEffect(Unit) {
            awaitDrawnFrame()
            onDisplayed()
        }
    }
}

@Composable
private fun BoxScope.Opening() {
    Column(
        modifier = Modifier
            .align(Alignment.Center)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        ContainedLoadingIndicator(Modifier.size(88.dp))
        Text(
            stringResource(R.string.viewer_opening),
            style = MaterialTheme.typography.titleMedium,
            color = Color.White,
        )
    }
}

@Composable
private fun BoxScope.Showing(
    whisp: OpenedWhisp,
    senderName: String,
    image: @Composable (File, () -> Unit) -> Unit,
    onDisplayed: () -> Unit,
) {
    when (whisp.mediaKind) {
        MediaKind.PHOTO -> image(File(whisp.plaintextPath), onDisplayed)
        MediaKind.VIDEO -> StatusPane(
            icon = Icons.Rounded.VideocamOff,
            title = stringResource(R.string.viewer_video_unsupported),
            modifier = Modifier.align(Alignment.Center),
        )
    }
    Box(
        Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .fillMaxHeight(0.2f)
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.5f), Color.Transparent))),
    )
    Row(
        modifier = Modifier
            .align(Alignment.TopStart)
            .safeDrawingPadding()
            .padding(start = 16.dp, top = 16.dp, end = 72.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(name = senderName, id = whisp.senderId, imageUrl = null, size = 40.dp, shape = CircleShape)
        Column(Modifier.padding(start = 12.dp)) {
            Text(senderName, style = MaterialTheme.typography.titleMediumEmphasized, color = Color.White)
            Text(
                stringResource(R.string.viewer_once),
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.8f),
            )
        }
    }
}

private val PreviewWhisp = OpenedWhisp("d1", "m1", "u1", MediaKind.PHOTO, "/preview.jpg")

@Composable
private fun PreviewPhoto(onDisplayed: () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.linearGradient(listOf(Color(0xFF1D3B53), Color(0xFF5A53B8), Color(0xFFEEB8CC)))),
    )
}

@Preview(name = "Viewer", device = "spec:width=411dp,height=891dp")
@Composable
private fun ViewerPreview() {
    ViewerScreen(
        state = ViewerUiState.Showing(PreviewWhisp),
        senderName = "Avery",
        onDisplayed = {},
        onClose = {},
        onRetry = {},
        image = { _, displayed -> PreviewPhoto(displayed) },
    )
}

@Preview(name = "Viewer, opening")
@Composable
private fun ViewerOpeningPreview() {
    ViewerScreen(ViewerUiState.Opening, "Avery", onDisplayed = {}, onClose = {}, onRetry = {})
}

@Preview(name = "Viewer, failed")
@Composable
private fun ViewerFailedPreview() {
    ViewerScreen(ViewerUiState.Failed(UiError.NotAvailableYet), "Avery", onDisplayed = {}, onClose = {}, onRetry = {})
}

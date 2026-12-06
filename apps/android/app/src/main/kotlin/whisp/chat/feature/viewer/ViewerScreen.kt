package whisp.chat.feature.viewer

import android.net.Uri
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.ui.compose.ContentFrame
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import coil3.compose.AsyncImage
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import whisp.chat.R
import whisp.chat.core.MediaKind
import whisp.chat.core.OpenedWhisp
import whisp.chat.data.UiError
import whisp.chat.data.message
import whisp.chat.feature.safety.SafetyMenuButton
import whisp.chat.feature.safety.SafetyMessage
import whisp.chat.feature.safety.SafetyPrompts
import whisp.chat.feature.safety.SafetyUser
import whisp.chat.feature.safety.UserSafetyViewModel
import whisp.chat.media.WhispPlayer
import whisp.chat.ui.components.Avatar
import whisp.chat.feature.send.SendTarget
import whisp.chat.ui.components.ErrorPane
import whisp.chat.ui.components.LightSystemBarIcons
import whisp.chat.ui.components.SecureWindow
import whisp.chat.ui.theme.WhispTheme
import java.io.File

/**
 * One whisp in a viewer queue, with who sent it (group queues mix senders).
 * [replyTo]: where Reply sends (the friend, or the group); null when the sender is
 * not someone you can send to, such as a stranger.
 */
@Serializable
data class ViewerItem(
    val deliveryId: String,
    val senderId: String,
    val senderName: String?,
    val replyTo: SendTarget? = null,
    val senderImageUrl: String? = null,
)

@Composable
fun ViewerRoute(
    viewModel: ViewerViewModel,
    items: List<ViewerItem>,
    safety: UserSafetyViewModel,
    onClosed: () -> Unit,
    /** Reply from the viewer: the camera, aimed at the sender or group. */
    onReply: (SendTarget) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Blocking the sender drops their whisps, so the viewer closes (Expo `onBlocked`).
    SafetyPrompts(safety) { message -> if (message is SafetyMessage.Blocked) viewModel.close() }
    LightSystemBarIcons()
    // Recents takes its snapshot before ON_STOP closes the viewer below.
    SecureWindow()
    // Leaving the app ends the viewing: plaintext must not outlive the screen.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.close() }
    LaunchedEffect(state) { if (state == ViewerUiState.Closed) onClosed() }
    val unknown = stringResource(R.string.inbox_unknown_sender)
    ViewerScreen(
        state = state,
        senderFor = { index -> items.getOrNull(index)?.let { it.senderName ?: unknown } ?: unknown },
        onDrawn = viewModel::onDrawn,
        onDisplayed = viewModel::onDisplayed,
        onNext = viewModel::next,
        onClose = viewModel::close,
        onRetry = viewModel::retry,
        screenTransition = LocalNavAnimatedContentScope.current.transition,
        safetyMenu = { index ->
            items.getOrNull(index)?.let { item ->
                SafetyMenuButton(SafetyUser(item.senderId, item.senderName ?: unknown), safety, tint = Color.White)
            }
        },
    )
}

@Composable
fun ViewerScreen(
    state: ViewerUiState,
    senderFor: (index: Int) -> String,
    /** The whisp's media first rendered, possibly still fading in. */
    onDrawn: (deliveryId: String) -> Unit,
    /** The whisp is fully on screen: acknowledge it. */
    onDisplayed: (deliveryId: String) -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    /** The navigation transition bringing this screen in, if any. */
    screenTransition: Transition<*>? = null,
    /** Report and block for the sender of the whisp at this index (Expo `SafetyMenu`). */
    safetyMenu: @Composable (index: Int) -> Unit = {},
    image: @Composable (File, String, onDisplayed: () -> Unit) -> Unit = { file, description, displayed ->
        DisplayedImage(file, description, displayed)
    },
    video: @Composable (File, String, onDisplayed: () -> Unit, onProgress: (Float) -> Unit) -> Unit =
        { file, description, displayed, progress -> DisplayedVideo(file, description, displayed, progress) },
) {
    // Dark regardless of theme: a viewer, like the camera, is about the media.
    WhispTheme(darkTheme = true) {
        val position = when (state) {
            is ViewerUiState.Opening -> state.position
            is ViewerUiState.Showing -> state.position
            is ViewerUiState.Failed -> state.position
            ViewerUiState.Closed -> null
        }
        val advanceLabel = stringResource(
            if (position?.isLast != false) R.string.viewer_close else R.string.viewer_next,
        )
        var videoProgress by remember(position?.index) { mutableFloatStateOf(0f) }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    role = Role.Button,
                    onClickLabel = advanceLabel,
                    onClick = onNext,
                ),
        ) {
            val motion = MaterialTheme.motionScheme
            AnimatedContent(
                targetState = state,
                contentKey = { current ->
                    when (current) {
                        is ViewerUiState.Showing -> "showing-${current.whisp.deliveryId}"
                        is ViewerUiState.Opening -> "opening-${current.position.index}"
                        is ViewerUiState.Failed -> "failed-${current.position.index}"
                        ViewerUiState.Closed -> "closed"
                    }
                },
                transitionSpec = { fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec()) },
                label = "viewer",
            ) { current ->
                Box(Modifier.fillMaxSize()) {
                    when (current) {
                        is ViewerUiState.Opening, ViewerUiState.Closed -> Opening()
                        is ViewerUiState.Showing -> {
                            val contentTransition = transition
                            val deliveryId = current.whisp.deliveryId
                            var drawn by remember { mutableStateOf(false) }
                            if (drawn) {
                                LaunchedEffect(Unit) {
                                    // Acknowledging retires the whisp for good: wait until
                                    // it is fully faded and scaled in, not just decoded.
                                    snapshotFlow {
                                        contentTransition.isRunning || screenTransition?.isRunning == true
                                    }.first { running -> !running }
                                    awaitDrawnFrame()
                                    onDisplayed(deliveryId)
                                }
                            }
                            val sender = senderFor(current.position.index)
                            Showing(
                                whisp = current.whisp,
                                senderName = sender,
                                image = image,
                                video = video,
                                onDisplayed = {
                                    drawn = true
                                    onDrawn(deliveryId)
                                },
                                onProgress = { videoProgress = it },
                            )
                        }
                        is ViewerUiState.Failed -> ErrorPane(
                            title = stringResource(R.string.viewer_failed),
                            error = current.error,
                            onRetry = onRetry,
                            modifier = Modifier.align(Alignment.Center),
                            // Core text is diagnostic (logged by the view model), like Expo's FailureCopy.open.
                            body = if (current.error is UiError.Problem) {
                                stringResource(R.string.failure_open)
                            } else {
                                current.error.message()
                            },
                        )
                    }
                }
            }
            if (position != null) {
                QueueProgress(
                    position = position,
                    currentProgress = if (state is ViewerUiState.Showing && state.whisp.mediaKind == MediaKind.VIDEO) {
                        videoProgress
                    } else {
                        null
                    },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .safeDrawingPadding()
                        .padding(horizontal = 12.dp, vertical = 6.dp),
                )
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
                    .padding(top = 20.dp, end = 12.dp)
                    .size(48.dp),
            ) {
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.viewer_close))
            }
            if (position != null) {
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .safeDrawingPadding()
                        .padding(top = 20.dp, end = 68.dp)
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.38f)),
                ) { safetyMenu(position.index) }
            }
            if (state is ViewerUiState.Failed && position?.isLast == false) {
                TextButton(
                    onClick = onNext,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .safeDrawingPadding()
                        .padding(bottom = 24.dp),
                ) { Text(stringResource(R.string.viewer_skip), color = Color.White) }
            }
        }
    }
}

/**
 * Story-style segments, one per whisp in the queue. The current video's segment is
 * a wavy indicator that fills as it plays; photos fill their segment at once.
 */
@Composable
private fun QueueProgress(position: ViewerPosition, currentProgress: Float?, modifier: Modifier = Modifier) {
    if (position.count <= 1 && currentProgress == null) return
    val description = stringResource(R.string.viewer_position, position.index + 1, position.count)
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .clearAndSetSemantics { contentDescription = description },
    ) {
        repeat(position.count) { index ->
            val segment = Modifier
                .weight(1f)
                .height(4.dp)
            when {
                index == position.index && currentProgress != null -> LinearWavyProgressIndicator(
                    progress = { currentProgress },
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.3f),
                    modifier = segment.height(10.dp),
                )
                else -> Box(
                    segment
                        .clip(RoundedCornerShape(50))
                        .background(if (index <= position.index) Color.White else Color.White.copy(alpha = 0.3f)),
                )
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

/**
 * Plays [file] from the private plaintext path, looping while it is open (it can
 * only be opened once). [onDisplayed] fires on the first rendered frame. No cache:
 * ExoPlayer reads the local file directly.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
private fun DisplayedVideo(file: File, description: String, onDisplayed: () -> Unit, onProgress: (Float) -> Unit) {
    val context = LocalContext.current
    val player = remember(file) {
        WhispPlayer.create(context).apply {
            repeatMode = Player.REPEAT_MODE_ONE
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
            playWhenReady = true
        }
    }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() = onDisplayed()
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    LaunchedEffect(player) {
        while (true) {
            val duration = player.duration
            if (duration > 0) onProgress((player.currentPosition.toFloat() / duration).coerceIn(0f, 1f))
            delay(50)
        }
    }
    ContentFrame(
        player = player,
        contentScale = ContentScale.Crop,
        modifier = Modifier
            .fillMaxSize()
            .semantics { contentDescription = description },
    )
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
    image: @Composable (File, String, () -> Unit) -> Unit,
    video: @Composable (File, String, () -> Unit, (Float) -> Unit) -> Unit,
    onDisplayed: () -> Unit,
    onProgress: (Float) -> Unit,
) {
    val file = File(whisp.plaintextPath)
    when (whisp.mediaKind) {
        MediaKind.PHOTO -> image(file, stringResource(R.string.viewer_photo_from, senderName), onDisplayed)
        MediaKind.VIDEO -> video(file, stringResource(R.string.viewer_video_from, senderName), onDisplayed, onProgress)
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
            .padding(start = 16.dp, top = 24.dp, end = 72.dp),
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

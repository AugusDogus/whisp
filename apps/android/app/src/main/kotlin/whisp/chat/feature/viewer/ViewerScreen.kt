package whisp.chat.feature.viewer

import android.net.Uri
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseIn
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Reply
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.compose.material3.toPath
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
import whisp.chat.core.FailureReason
import whisp.chat.core.MediaKind
import whisp.chat.core.OpenedWhisp
import whisp.chat.data.UiError
import whisp.chat.data.message
import whisp.chat.feature.safety.SafetyMenuButton
import whisp.chat.feature.safety.SafetyMessage
import whisp.chat.feature.safety.SafetyPrompts
import whisp.chat.feature.safety.SafetyUser
import whisp.chat.feature.safety.UserSafetyViewModel
import whisp.chat.feature.send.SendTarget
import whisp.chat.media.WhispPlayer
import whisp.chat.ui.app.sharedAvatar
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.BURN_MS
import whisp.chat.ui.components.SecureWindow
import whisp.chat.ui.components.StatusPane
import whisp.chat.ui.components.burnOut
import whisp.chat.ui.components.icon
import whisp.chat.ui.components.rememberWhispHaptics
import whisp.chat.ui.theme.LocalReduceMotion
import whisp.chat.ui.theme.WhispDarkScope
import whisp.chat.ui.theme.WhispTheme
import java.io.File
import java.time.Instant
import whisp.chat.ui.components.relativeToNow
import kotlin.math.hypot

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
    /** When it arrived (epoch millis), for the header's "1 min. ago"; null when unknown. */
    val receivedAtMillis: Long? = null,
)

@Composable
fun ViewerRoute(
    viewModel: ViewerViewModel,
    items: List<ViewerItem>,
    safety: UserSafetyViewModel,
    onClosed: () -> Unit,
    /** Reply from the viewer: the camera, aimed at the sender or group. */
    onReply: (SendTarget) -> Unit = {},
    /** The avatar this was opened from (shared element), if any. */
    source: String? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Blocking the sender drops their whisps, so the viewer closes (Expo `onBlocked`).
    SafetyPrompts(safety) { message -> if (message is SafetyMessage.Blocked) viewModel.close() }
    // Recents takes its snapshot before ON_STOP closes the viewer below.
    SecureWindow()
    // Leaving the app ends the viewing: plaintext must not outlive the screen.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { viewModel.close() }
    val reduceMotion = LocalReduceMotion.current
    // Tapping past the last photo burns it before the viewer leaves.
    var burningLast by remember { mutableStateOf(false) }
    LaunchedEffect(state) {
        if (state == ViewerUiState.Closed) {
            if (burningLast) delay(BURN_MS.toLong())
            onClosed()
        }
    }
    val unknown = stringResource(R.string.inbox_unknown_sender)
    ViewerScreen(
        state = state,
        items = items,
        unknownSender = unknown,
        source = source,
        onDrawn = viewModel::onDrawn,
        onDisplayed = viewModel::onDisplayed,
        onNext = {
            val current = state
            burningLast = !reduceMotion && current is ViewerUiState.Showing && current.position.isLast &&
                current.whisp.mediaKind == MediaKind.PHOTO
            viewModel.next()
        },
        onClose = viewModel::close,
        onRetry = viewModel::retry,
        onReply = { target ->
            viewModel.close()
            onReply(target)
        },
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
    items: List<ViewerItem>,
    /** The whisp's media first rendered, possibly still fading in. */
    onDrawn: (deliveryId: String) -> Unit,
    /** The whisp is fully on screen: acknowledge it. */
    onDisplayed: (deliveryId: String) -> Unit,
    onNext: () -> Unit,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onReply: (SendTarget) -> Unit = {},
    unknownSender: String = "",
    /** The avatar the viewer was opened from: its face is the header's (shared element). */
    source: String? = null,
    /** The navigation transition bringing this screen in, if any. */
    screenTransition: Transition<*>? = null,
    /** Report and block for the sender of the whisp at this index (Expo `SafetyMenu`). */
    safetyMenu: @Composable (index: Int) -> Unit = {},
    /** The header's clock: "5 min. ago" is measured from here. */
    now: Instant = Instant.now(),
    image: @Composable (File, String, onDisplayed: () -> Unit) -> Unit = { file, description, displayed ->
        DisplayedImage(file, description, displayed)
    },
    video: @Composable (File, String, onDisplayed: () -> Unit, onProgress: (Float) -> Unit) -> Unit =
        { file, description, displayed, progress -> DisplayedVideo(file, description, displayed, progress) },
) = WhispDarkScope {
    // Dark regardless of theme: a viewer, like the camera, is about the media.
    val position = when (state) {
        is ViewerUiState.Opening -> state.position
        is ViewerUiState.Showing -> state.position
        is ViewerUiState.Failed -> state.position
        ViewerUiState.Closed -> null
    }
    val item = position?.let { items.getOrNull(it.index) }
    val senderName = item?.senderName ?: unknownSender
    val advanceLabel = stringResource(
        if (position?.isLast != false) R.string.viewer_close else R.string.viewer_next,
    )
    val replyLabel = stringResource(R.string.viewer_reply)
    val closeLabel = stringResource(R.string.viewer_close)
    val haptics = rememberWhispHaptics()
    val reduceMotion = LocalReduceMotion.current
    var videoProgress by remember(position?.index) { mutableFloatStateOf(0f) }
    // Only a tap to advance burns the outgoing photo; Close and Reply leave at once.
    var advancing by remember { mutableStateOf(false) }
    val next = {
        haptics.tick()
        advancing = true
        onNext()
    }
    val close = {
        advancing = false
        onClose()
    }
    val reply = item?.replyTo?.let { target ->
        {
            haptics.confirm()
            advancing = false
            onReply(target)
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(WhispTheme.brand.ink)
            .emberBackdrop()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClickLabel = advanceLabel,
                onClick = next,
            )
            .semantics {
                customActions = buildList {
                    add(CustomAccessibilityAction(advanceLabel) { next(); true })
                    if (reply != null) add(CustomAccessibilityAction(replyLabel) { reply(); true })
                    add(CustomAccessibilityAction(closeLabel) { close(); true })
                }
            },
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
            transitionSpec = {
                val leaving = initialState
                if (advancing && !reduceMotion && leaving is ViewerUiState.Showing && leaving.whisp.mediaKind == MediaKind.PHOTO) {
                    // The photo burns away on top while the next one decrypts beneath.
                    ContentTransform(
                        targetContentEnter = fadeIn(motion.defaultEffectsSpec()),
                        initialContentExit = ExitTransition.KeepUntilTransitionsFinished,
                        targetContentZIndex = -1f,
                    )
                } else {
                    fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                }
            },
            label = "viewer",
        ) { current ->
            Box(Modifier.fillMaxSize()) {
                when (current) {
                    is ViewerUiState.Opening -> Opening(item = items.getOrNull(current.position.index), unknownSender, source)
                    ViewerUiState.Closed -> Unit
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
                        val burn by contentTransition.animateFloat(
                            transitionSpec = { tween(BURN_MS, easing = EaseIn) },
                            label = "burn",
                        ) { phase -> if (phase == EnterExitState.PostExit && advancing && !reduceMotion) 1f else 0f }
                        LaunchedEffect(burn > 0f) { if (burn > 0f) haptics.gestureEnd() }
                        val showingItem = items.getOrNull(current.position.index)
                        Showing(
                            whisp = current.whisp,
                            position = current.position,
                            senderName = showingItem?.senderName ?: unknownSender,
                            image = image,
                            video = video,
                            burn = { burn },
                            onDisplayed = {
                                drawn = true
                                onDrawn(deliveryId)
                            },
                            onProgress = { videoProgress = it },
                        )
                    }
                    is ViewerUiState.Failed -> FailedPane(
                        error = current.error,
                        isLast = current.position.isLast,
                        onRetry = onRetry,
                        onNext = next,
                        onReply = reply,
                    )
                }
            }
        }
        if (position != null) {
            Fuse(
                position = position,
                videoProgress = if (state is ViewerUiState.Showing && state.whisp.mediaKind == MediaKind.VIDEO) videoProgress else null,
                // No timer runs on what isn't on screen: decrypting or failed, the segment waits unlit.
                lit = state is ViewerUiState.Showing,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .safeDrawingPadding()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        if (item != null && state !is ViewerUiState.Opening) {
            Header(
                item = item,
                senderName = senderName,
                source = source,
                now = now,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .safeDrawingPadding()
                    .padding(start = 16.dp, top = 22.dp, end = 128.dp),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .safeDrawingPadding()
                .padding(top = 20.dp, end = 12.dp),
        ) {
            if (position != null) {
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.38f)),
                ) { safetyMenu(position.index) }
                Spacer(Modifier.width(8.dp))
            }
            FilledTonalIconButton(
                onClick = close,
                colors = IconButtonDefaults.filledTonalIconButtonColors(
                    containerColor = Color.Black.copy(alpha = 0.38f),
                    contentColor = Color.White,
                ),
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier.size(48.dp),
            ) {
                Icon(Icons.Rounded.Close, contentDescription = closeLabel)
            }
        }
        if (state is ViewerUiState.Showing) {
            Footer(
                reply = reply,
                replyTo = item?.replyTo,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .safeDrawingPadding()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            )
        }
    }
}

/** A warm glow on the ink, so nothing here is ever flat black. */
private fun Modifier.emberBackdrop(): Modifier = drawBehind {
    drawRect(
        Brush.radialGradient(
            0f to Color(0xFF541F0D).copy(alpha = 0.9f),
            1f to Color.Transparent,
            center = Offset(size.width / 2, size.height * 0.42f),
            radius = size.maxDimension * 0.7f,
        ),
    )
}

@Composable
private fun Header(item: ViewerItem, senderName: String, source: String?, now: Instant, modifier: Modifier = Modifier) {
    val group = item.replyTo as? SendTarget.Group
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.semantics(mergeDescendants = true) {}) {
        Avatar(
            name = senderName,
            id = item.senderId,
            imageUrl = item.senderImageUrl,
            size = 40.dp,
            modifier = Modifier.sharedAvatar(source),
        )
        Column(Modifier.padding(start = 12.dp)) {
            Text(
                senderName,
                style = MaterialTheme.typography.titleMediumEmphasized,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            // "5 min. ago · in climbing crew": when, then where, on one line.
            val time = item.receivedAtMillis?.let { Instant.ofEpochMilli(it).relativeToNow(now) }
            val where = group?.let { stringResource(R.string.viewer_in_group, it.name) }
            val detail = listOfNotNull(time, where).joinToString(" · ")
            if (detail.isNotEmpty()) {
                Text(
                    detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.8f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** The footer's chip and Reply share one height and baseline. */
private val FooterHeight = 52.dp

/** "Opens once" and Reply, in the bottom third where the thumb is. */
@Composable
private fun Footer(reply: (() -> Unit)?, replyTo: SendTarget?, modifier: Modifier = Modifier) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = modifier.fillMaxWidth(),
    ) {
        // A label, not a control: TalkBack reads it as text.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .height(FooterHeight)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.45f))
                .padding(horizontal = 16.dp)
                .semantics(mergeDescendants = true) {},
        ) {
            Icon(Icons.Rounded.Visibility, contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(stringResource(R.string.viewer_opens_once), color = Color.White, style = MaterialTheme.typography.labelLarge)
        }
        if (reply != null && replyTo != null) {
            // The loop-closing action: a bright pill that holds up on any photo.
            Button(
                onClick = reply,
                shapes = ButtonDefaults.shapesFor(FooterHeight),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White.copy(alpha = 0.92f),
                    contentColor = WhispTheme.brand.onEmber,
                ),
                contentPadding = ButtonDefaults.contentPaddingFor(FooterHeight),
                modifier = Modifier.height(FooterHeight),
            ) {
                Icon(Icons.AutoMirrored.Rounded.Reply, contentDescription = null, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.viewer_reply), style = MaterialTheme.typography.titleMediumEmphasized)
            }
        }
    }
}

/**
 * Story segments as a fuse (spec 3.6): one per whisp, 3dp, the active one's edge
 * carrying a flickering spark. A video's segment is a wavy line that fills as it
 * plays. A single photo has no bar.
 */
@Composable
private fun Fuse(position: ViewerPosition, videoProgress: Float?, lit: Boolean, modifier: Modifier = Modifier) {
    if (position.count <= 1 && videoProgress == null) return
    val description = stringResource(R.string.viewer_position, position.index + 1, position.count)
    val brand = WhispTheme.brand
    val ambient = WhispTheme.ambientMotion
    val flicker = if (ambient) {
        rememberInfiniteTransition(label = "spark").animateFloat(
            initialValue = 0.8f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(140, easing = LinearEasing), androidx.compose.animation.core.RepeatMode.Reverse),
            label = "flicker",
        )
    } else {
        null
    }
    Row(
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = modifier
            .fillMaxWidth()
            .height(12.dp)
            .clearAndSetSemantics { contentDescription = description },
    ) {
        repeat(position.count) { index ->
            val active = index == position.index
            val segment = Modifier.weight(1f)
            when {
                active && videoProgress != null -> LinearWavyProgressIndicator(
                    progress = { videoProgress },
                    color = Color.White,
                    trackColor = Color.White.copy(alpha = 0.25f),
                    modifier = segment.height(10.dp),
                )
                else -> Box(
                    segment
                        .height(3.dp)
                        .clip(RoundedCornerShape(50))
                        .background(
                            if (index < position.index || (active && lit)) Color.White else Color.White.copy(alpha = 0.25f),
                        ),
                )
            }
        }
    }
    // The spark rides the burning edge: the end of the active segment (static when frozen).
    if (lit) {
        BoxWithConstraints(modifier.fillMaxWidth().height(12.dp)) {
            val gaps = 4.dp * (position.count - 1)
            val segmentWidth = (maxWidth - gaps) / position.count
            val fraction = videoProgress ?: 1f
            val x = (segmentWidth + 4.dp) * position.index + segmentWidth * fraction
            Box(
                Modifier
                    .padding(start = (x - 6.dp).coerceAtLeast(0.dp))
                    .align(Alignment.CenterStart)
                    .size(12.dp)
                    .graphicsLayer { alpha = flicker?.value ?: 1f }
                    .background(
                        Brush.radialGradient(listOf(brand.flare, brand.ember.copy(alpha = 0.8f), Color.Transparent)),
                        CircleShape,
                    ),
            )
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


/**
 * Decrypting: the sender's face on a turning ember cookie, an expressive loading
 * indicator and "Decrypting". Never a black screen with a bare spinner.
 */
@Composable
private fun BoxScope.Opening(item: ViewerItem?, unknownSender: String, source: String?) {
    val brand = WhispTheme.brand
    val ambient = WhispTheme.ambientMotion
    val turn = if (ambient) {
        rememberInfiniteTransition(label = "decrypt").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(14_000, easing = LinearEasing)),
            label = "turn",
        )
    } else {
        null
    }
    val name = item?.senderName ?: unknownSender
    val cookie = MaterialShapes.Cookie9Sided.toShape()
    Column(
        modifier = Modifier
            .align(Alignment.Center)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(136.dp)
                    .graphicsLayer { rotationZ = turn?.value ?: 0f }
                    .background(
                        Brush.radialGradient(listOf(brand.ember, brand.ember.copy(alpha = 0.55f))),
                        cookie,
                    ),
            )
            if (item != null) {
                Avatar(
                    name = name,
                    id = item.senderId,
                    imageUrl = item.senderImageUrl,
                    size = 96.dp,
                    modifier = Modifier.sharedAvatar(source),
                )
            }
        }
        Spacer(Modifier.height(28.dp))
        LoadingIndicator(color = brand.flare, modifier = Modifier.size(48.dp))
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.viewer_opening),
            style = MaterialTheme.typography.titleMedium,
            color = Color.White.copy(alpha = 0.8f),
        )
    }
}

/**
 * A cookie that grows from the avatar's size to cover the screen (the bloom).
 * [progress] 0 is a 96dp Cookie9; 1 is a circle past the screen's corners.
 */
private class BloomShape(private val morph: Morph, private val progress: Float, private val startRadius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        if (progress >= 1f) return Outline.Rectangle(androidx.compose.ui.geometry.Rect(Offset.Zero, size))
        val end = hypot(size.width, size.height) / 2f * 1.05f
        val radius = startRadius + (end - startRadius) * progress
        val path = morph.toPath(progress = progress, path = Path())
        path.transform(androidx.compose.ui.graphics.Matrix().apply { scale(radius * 2f, radius * 2f) })
        val bounds = path.getBounds()
        path.translate(Offset(size.width / 2f, size.height / 2f) - bounds.center)
        return Outline.Generic(path)
    }
}

@Composable
private fun BoxScope.Showing(
    whisp: OpenedWhisp,
    position: ViewerPosition,
    senderName: String,
    image: @Composable (File, String, () -> Unit) -> Unit,
    video: @Composable (File, String, () -> Unit, (Float) -> Unit) -> Unit,
    burn: () -> Float,
    onDisplayed: () -> Unit,
    onProgress: (Float) -> Unit,
) {
    val file = File(whisp.plaintextPath)
    val ambient = WhispTheme.ambientMotion
    val haptics = rememberWhispHaptics()
    val bloom = remember { Animatable(if (ambient) 0f else 1f) }
    val morph = remember { Morph(MaterialShapes.Cookie9Sided, MaterialShapes.Circle) }
    val slow = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    var revealed by remember { mutableStateOf(!ambient) }
    val reveal = {
        if (!revealed) {
            revealed = true
            haptics.confirm()
        }
        onDisplayed()
    }
    LaunchedEffect(revealed) { if (revealed && bloom.value < 1f) bloom.animateTo(1f, slow) }
    val startRadius = with(androidx.compose.ui.platform.LocalDensity.current) { 48.dp.toPx() }
    val announcement = stringResource(
        if (whisp.mediaKind == MediaKind.VIDEO) R.string.viewer_announce_video else R.string.viewer_announce_photo,
        senderName,
        position.index + 1,
        position.count,
    )
    Box(
        Modifier
            .fillMaxSize()
            .burnOut(burn, shader = whisp.mediaKind == MediaKind.PHOTO)
            .graphicsLayer {
                shape = BloomShape(morph, bloom.value, startRadius)
                clip = true
            },
    ) {
        when (whisp.mediaKind) {
            MediaKind.PHOTO -> image(file, stringResource(R.string.viewer_photo_from, senderName), reveal)
            MediaKind.VIDEO -> video(file, stringResource(R.string.viewer_video_from, senderName), reveal, onProgress)
        }
        Box(
            Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.2f)
                .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.5f), Color.Transparent))),
        )
        Box(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .fillMaxHeight(0.2f)
                .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.45f)))),
        )
    }
    // TalkBack hears who it is from and where in the queue, once it is on screen.
    if (revealed) {
        Box(
            Modifier
                .size(1.dp)
                .semantics {
                    contentDescription = announcement
                    liveRegion = LiveRegionMode.Polite
                },
        )
    }
}

/**
 * Already opened, expired or failed: a spent ember (an ash circle), the reason,
 * and never a dead end: Next or Close, and Reply.
 */
@Composable
private fun BoxScope.FailedPane(
    error: UiError,
    isLast: Boolean,
    onRetry: () -> Unit,
    onNext: () -> Unit,
    onReply: (() -> Unit)?,
) {
    val alreadyOpened = (error as? UiError.Failure)?.reason == FailureReason.ALREADY_VIEWED
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Color.White) {
    StatusPane(
        icon = if (alreadyOpened) Icons.Rounded.LocalFireDepartment else error.icon(),
        title = stringResource(if (alreadyOpened) R.string.viewer_already_opened else R.string.viewer_failed),
        body = when {
            alreadyOpened -> stringResource(R.string.viewer_already_opened_body)
            // Core text is diagnostic (logged by the view model), like Expo's FailureCopy.open.
            error is UiError.Problem -> stringResource(R.string.failure_open)
            else -> error.message()
        },
        actionLabel = if (error.retryable) stringResource(R.string.action_try_again) else null,
        onAction = onRetry,
        heroShape = MaterialShapes.Circle,
        heroSize = 120.dp,
        heroContainer = Color.White.copy(alpha = 0.08f),
        heroContent = Color.White.copy(alpha = 0.6f),
        modifier = Modifier.align(Alignment.Center),
        footer = {
            // Try again (above, when it can help) is the one filled action; moving on is a connected pair.
            Row(
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
                modifier = Modifier.padding(top = 8.dp),
            ) {
                FilledTonalButton(
                    onClick = onNext,
                    shapes = if (onReply != null) {
                        ButtonDefaults.shapes(
                            shape = ButtonGroupDefaults.connectedLeadingButtonShape,
                            pressedShape = ButtonGroupDefaults.connectedLeadingButtonPressShape,
                        )
                    } else {
                        ButtonDefaults.shapes()
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(if (isLast) R.string.viewer_close else R.string.viewer_next))
                }
                if (onReply != null) {
                    FilledTonalButton(
                        onClick = onReply,
                        shapes = ButtonDefaults.shapes(
                            shape = ButtonGroupDefaults.connectedTrailingButtonShape,
                            pressedShape = ButtonGroupDefaults.connectedTrailingButtonPressShape,
                        ),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(Icons.AutoMirrored.Rounded.Reply, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
                        Text(stringResource(R.string.viewer_reply))
                    }
                }
            }
        },
    )
    }
}


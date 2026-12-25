package whisp.chat.feature.viewer

import android.content.Context
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.scaleIn
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalWindowInfo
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
import androidx.compose.material.icons.rounded.PlayArrow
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
import androidx.compose.ui.keepScreenOn
import androidx.compose.ui.layout.ContentScale
import androidx.compose.material.icons.rounded.BrokenImage
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.blur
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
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

/**
 * Whether a tap here leaves by burning over the screen beneath: only past the last
 * whisp, and only a photo that is on screen.
 */
internal fun ViewerUiState.burnsAwayOnNext(reduceMotion: Boolean): Boolean =
    !reduceMotion && this is ViewerUiState.Showing && position.isLast && whisp.mediaKind == MediaKind.PHOTO

/**
 * How the viewer route leaves, read by its pop transition. [BurnsAway]: tapping
 * past the last photo pops at once, and the photo burns on top of the screen
 * beneath (the burnt holes show it), so the end is never an empty backdrop.
 */
enum class ViewerExit {
    Plain,
    BurnsAway,
    ;

    companion object {
        /** Set by [ViewerRoute] just before it pops; only the main thread touches it. */
        var current: ViewerExit = Plain
    }
}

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
    covered: Boolean = false,
) {
    // A notification can arrive while the shade covers a still-resumed activity.
    // Never render or acknowledge the old viewer behind the opening screen.
    if (covered) {
        LaunchedEffect(viewModel) {
            viewModel.close()
            onClosed()
        }
        return
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val upNext by viewModel.upNext.collectAsStateWithLifecycle()
    // Blocking the sender drops their whisps, so the viewer closes (Expo `onBlocked`).
    SafetyPrompts(safety) { message -> if (message is SafetyMessage.Blocked) viewModel.close() }
    CloseWhenStopped(viewModel)
    val reduceMotion = LocalReduceMotion.current
    // Tapping past the last photo burns it over the screen the viewer returns to.
    var burnsAway by remember { mutableStateOf(false) }
    // Back, X and Reply leave plainly unless this viewer decides otherwise.
    LaunchedEffect(Unit) { ViewerExit.current = ViewerExit.Plain }
    LaunchedEffect(state) {
        if (state == ViewerUiState.Closed) {
            ViewerExit.current = if (burnsAway) ViewerExit.BurnsAway else ViewerExit.Plain
            onClosed()
        } else if (state is ViewerUiState.Opening || state is ViewerUiState.Showing) {
            delay(15_000)
            viewModel.reportSlowViewer()
        }
    }
    val unknown = stringResource(R.string.inbox_unknown_sender)
    ViewerScreen(
        state = state,
        items = items,
        upNext = upNext,
        unknownSender = unknown,
        source = source,
        onDrawn = viewModel::onDrawn,
        onDisplayed = viewModel::onDisplayed,
        onNext = {
            burnsAway = state.burnsAwayOnNext(reduceMotion)
            viewModel.next()
        },
        onSkipFailed = viewModel::skipFailed,
        onClose = viewModel::close,
        onRetry = viewModel::retry,
        onUnreadable = viewModel::onUnreadable,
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

/**
 * Leaving the app ends the viewing: plaintext must not outlive the screen. A rotation,
 * resize or fold also stops the activity, but the user never left.
 */
@Composable
internal fun CloseWhenStopped(viewModel: ViewerViewModel) {
    val activity = LocalActivity.current
    LifecycleEventEffect(Lifecycle.Event.ON_START) { viewModel.onStart() }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        viewModel.onStop(recreating = activity?.isChangingConfigurations == true)
    }
}

@Composable
fun ViewerScreen(
    state: ViewerUiState,
    items: List<ViewerItem>,
    /** The media first rendered, possibly still blooming in. */
    onDrawn: (deliveryId: String) -> Unit,
    /** The whisp is fully on screen: acknowledge it. */
    onDisplayed: (deliveryId: String) -> Unit,
    onNext: () -> Unit,
    onSkipFailed: () -> Unit = onNext,
    onClose: () -> Unit,
    onRetry: () -> Unit,
    onReply: (SendTarget) -> Unit = {},
    /** The whisp's media could not be decoded or played before it was drawn. */
    onUnreadable: (deliveryId: String) -> Unit = {},
    /** The next whisp, already decrypted: its photo is decoded before the tap. */
    upNext: OpenedWhisp? = null,
    unknownSender: String = "",
    /** The avatar the viewer was opened from: its face is the decrypt hero's (shared element). */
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
        is ViewerUiState.Unreadable -> state.position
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
    // The tap past the last photo: the screen beneath shows through its burn.
    var burnsAway by remember { mutableStateOf(false) }
    val next = {
        haptics.tick()
        advancing = true
        burnsAway = state.burnsAwayOnNext(reduceMotion)
        onNext()
    }
    val close = {
        advancing = false
        burnsAway = false
        onClose()
    }
    var revealed by remember(state) { mutableStateOf(false) }
    val canTap = state is ViewerUiState.Showing && revealed
    val canReply = canTap || state is ViewerUiState.Unreadable || (state is ViewerUiState.Failed && !state.canSkipForNow)
    val reply = item?.replyTo?.takeIf { canReply }?.let { target ->
        {
            haptics.confirm()
            advancing = false
            burnsAway = false
            onReply(target)
        }
    }
    // Photos decode off the main thread, the next one before its tap.
    val context = LocalContext.current
    val decodeScope = rememberCoroutineScope()
    val window = LocalWindowInfo.current.containerSize
    val photos = remember(context) {
        ViewerPhotos.coil(context, decodeScope, window.width.coerceAtLeast(1), window.height.coerceAtLeast(1))
    }
    val currentPhoto = (state as? ViewerUiState.Showing)?.whisp?.takeIf { it.mediaKind == MediaKind.PHOTO }?.plaintextPath
    val nextPhoto = upNext?.takeIf { it.mediaKind == MediaKind.PHOTO }?.plaintextPath
    LaunchedEffect(nextPhoto) { nextPhoto?.let(photos::prepare) }
    LaunchedEffect(currentPhoto, nextPhoto) {
        photos.retain(setOfNotNull(currentPhoto, nextPhoto))
    }
    // One turn for the decrypt hero, wherever it is drawn, so it never jumps.
    val ambient = WhispTheme.ambientMotion
    val turn = if (ambient) {
        rememberInfiniteTransition(label = "decrypt").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(DECRYPT_TURN_MS, easing = LinearEasing)),
            label = "turn",
        )
    } else {
        null
    }
    val leaving = state == ViewerUiState.Closed && burnsAway
    val tap = if (canTap) {
        Modifier.clickable(
            interactionSource = remember { MutableInteractionSource() },
            indication = null,
            role = Role.Button,
            onClickLabel = advanceLabel,
            onClick = next,
        )
    } else Modifier
    Box(
        modifier = Modifier
            .fillMaxSize()
            // Burning past the last photo: the screen beneath shows through the holes.
            .then(if (leaving) Modifier else Modifier.background(WhispTheme.brand.ink).inkBackdrop())
            .then(tap)
            .semantics {
                customActions = buildList {
                    if (canTap && position?.isLast == false) add(CustomAccessibilityAction(advanceLabel) { next(); true })
                    if (reply != null) add(CustomAccessibilityAction(replyLabel) { reply(); true })
                    add(CustomAccessibilityAction(closeLabel) { close(); true })
                }
            },
    ) {
        val motion = MaterialTheme.motionScheme
        val viewer = updateTransition(state, label = "viewer")
        CompositionLocalProvider(LocalViewerPhotos provides photos) {
        viewer.AnimatedContent(
            contentKey = { current ->
                when (current) {
                    is ViewerUiState.Showing -> "showing-${current.whisp.deliveryId}"
                    is ViewerUiState.Opening -> "opening-${current.position.index}"
                    is ViewerUiState.Failed -> "failed-${current.position.index}"
                    is ViewerUiState.Unreadable -> "unreadable-${current.position.index}"
                    ViewerUiState.Closed -> "closed"
                }
            },
            transitionSpec = {
                val outgoing = initialState
                when {
                    advancing && !reduceMotion && outgoing is ViewerUiState.Showing && outgoing.whisp.mediaKind == MediaKind.PHOTO ->
                        // The photo burns away on top; the next one is already there beneath.
                        ContentTransform(
                            targetContentEnter = EnterTransition.None,
                            initialContentExit = ExitTransition.KeepUntilTransitionsFinished,
                            targetContentZIndex = -1f,
                        )
                    // The decrypt hero is drawn under the media until it blooms: no swap to see.
                    outgoing is ViewerUiState.Opening && targetState is ViewerUiState.Showing ->
                        ContentTransform(EnterTransition.None, fadeOut(motion.defaultEffectsSpec()), targetContentZIndex = 1f)
                    else -> fadeIn(motion.defaultEffectsSpec()) togetherWith fadeOut(motion.fastEffectsSpec())
                }
            },
        ) { current ->
            Box(Modifier.fillMaxSize()) {
                when (current) {
                    // The first whisp's face arrives from the avatar it was opened from.
                    is ViewerUiState.Opening -> DecryptingHero(
                        items.getOrNull(current.position.index),
                        unknownSender,
                        source.takeIf { current.position.index == 0 },
                        turn = { turn?.value ?: 0f },
                    )
                    ViewerUiState.Closed -> Unit
                    is ViewerUiState.Showing -> {
                        val contentTransition = transition
                        val deliveryId = current.whisp.deliveryId
                        // Bloom out of the decrypt hero the first time; after a tap the burn is the transition.
                        val bloomIn = remember { viewer.currentState !is ViewerUiState.Showing }
                        var drawn by remember { mutableStateOf(false) }
                        // The bloom has opened all the way (at once when it does not bloom).
                        var settled by remember { mutableStateOf(false) }
                        if (drawn && settled) {
                            LaunchedEffect(Unit) {
                                // Acknowledging retires the whisp for good: wait until
                                // it is fully on screen, not just decoded or still blooming.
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
                        LaunchedEffect(burn > 0f) {
                            if (burn > 0f) haptics.gestureEnd()
                        }
                        val showingItem = items.getOrNull(current.position.index)
                        CompositionLocalProvider(LocalMediaUnreadable provides { onUnreadable(deliveryId) }) {
                        Showing(
                            whisp = current.whisp,
                            position = current.position,
                            senderName = showingItem?.senderName ?: unknownSender,
                            image = image,
                            video = video,
                            bloomIn = bloomIn,
                            burn = { burn },
                            onDisplayed = {
                                drawn = true
                                if (current == state) revealed = true
                                onDrawn(deliveryId)
                            },
                            onProgress = { videoProgress = it },
                            onSettled = { settled = true },
                            // Until the photo draws: the same hero, same turn, so it blooms out of the face.
                            waiting = { DecryptingHero(showingItem, unknownSender, source = null, turn = { turn?.value ?: 0f }) },
                        )
                        }
                    }
                    is ViewerUiState.Failed -> FailedPane(
                        failure = current,
                        onRetry = onRetry,
                        onNext = onSkipFailed,
                        onReply = reply,
                    )
                    is ViewerUiState.Unreadable -> ProblemPane(
                        icon = Icons.Rounded.BrokenImage,
                        title = stringResource(R.string.viewer_unreadable_title),
                        body = stringResource(
                            if (current.kind == MediaKind.VIDEO) R.string.viewer_unplayable_body else R.string.viewer_unreadable_body,
                        ),
                        retryable = true,
                        isLast = current.position.isLast,
                        onRetry = onRetry,
                        onNext = onSkipFailed,
                        onReply = reply,
                    )
                }
            }
        }
        }
        if (position != null) {
            Fuse(
                position = position,
                video = state is ViewerUiState.Showing && state.whisp.mediaKind == MediaKind.VIDEO,
                // Read only where it is drawn, so the 20 Hz updates never recompose the viewer.
                videoProgress = { videoProgress },
                // No timer runs on what isn't on screen: decrypting or failed, the segment waits unlit.
                lit = state is ViewerUiState.Showing,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .safeDrawingPadding()
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        if (item != null) {
            Header(
                item = item,
                senderName = senderName,
                // While decrypting, the face is the hero in the middle; the header names it.
                showFace = when (state) {
                    is ViewerUiState.Showing -> revealed
                    is ViewerUiState.Failed, is ViewerUiState.Unreadable -> true
                    else -> false
                },
                now = now,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .safeDrawingPadding()
                    .padding(start = 16.dp, top = 22.dp, end = 128.dp),
            )
        }
        if (position != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .safeDrawingPadding()
                    .padding(top = 20.dp, end = 12.dp),
            ) {
                Box(
                    Modifier
                        .clip(CircleShape)
                        .background(Color.Black.copy(alpha = 0.38f)),
                ) { safetyMenu(position.index) }
                Spacer(Modifier.width(8.dp))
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
        }
        if (state is ViewerUiState.Opening || (state is ViewerUiState.Showing && !revealed)) {
            var slow by remember(position) { mutableStateOf(false) }
            LaunchedEffect(position) {
                delay(3_000)
                slow = true
            }
            if (slow) Text(
                stringResource(R.string.viewer_still_loading),
                color = Color.White,
                modifier = Modifier.align(Alignment.Center).offset(y = 96.dp).semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        if (canTap) {
            Footer(
                reply = reply,
                replyTo = item?.replyTo,
                isLast = state.position.isLast,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .safeDrawingPadding()
                    .padding(horizontal = 16.dp, vertical = 16.dp),
            )
        }
    }
}

/** The decrypt hero's face, for tests: the bloom grows out of exactly where it is. */
internal const val DECRYPT_FACE_TAG = "decrypt-face"

/** The decrypt hero's halo, which the face is centered in. */
private val HeroHalo = 200.dp

/** One turn of the decrypt hero's cookie (iOS turns its ring at the same pace). */
private const val DECRYPT_TURN_MS = 2_600

/** A soft graphite lift on the ink, so nothing here is ever flat black. */
private fun Modifier.inkBackdrop(): Modifier = drawBehind {
    drawRect(
        Brush.radialGradient(
            0f to Color(0xFF26262B).copy(alpha = 0.9f),
            1f to Color.Transparent,
            center = Offset(size.width / 2, size.height * 0.42f),
            radius = size.maxDimension * 0.7f,
        ),
    )
}

@Composable
private fun Header(item: ViewerItem, senderName: String, showFace: Boolean, now: Instant, modifier: Modifier = Modifier) {
    val group = item.replyTo as? SendTarget.Group
    Row(verticalAlignment = Alignment.CenterVertically, modifier = modifier.semantics(mergeDescendants = true) {}) {
        AnimatedVisibility(
            visible = showFace,
            enter = fadeIn(MaterialTheme.motionScheme.defaultEffectsSpec()) +
                scaleIn(MaterialTheme.motionScheme.defaultSpatialSpec(), initialScale = 0.6f),
            exit = fadeOut(MaterialTheme.motionScheme.fastEffectsSpec()),
        ) {
            Avatar(
                name = senderName,
                id = item.senderId,
                imageUrl = item.senderImageUrl,
                size = 40.dp,
                modifier = Modifier.padding(end = 12.dp),
            )
        }
        Column {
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
private fun Footer(reply: (() -> Unit)?, replyTo: SendTarget?, isLast: Boolean, modifier: Modifier = Modifier) {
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
            Text(
                stringResource(if (isLast) R.string.viewer_hint_close else R.string.viewer_hint_next),
                color = Color.White,
                style = MaterialTheme.typography.labelLarge,
            )
        }
        if (reply != null && replyTo != null) {
            // The loop-closing action: a bright pill that holds up on any photo.
            Button(
                onClick = reply,
                shapes = ButtonDefaults.shapesFor(FooterHeight),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color.White.copy(alpha = 0.92f),
                    contentColor = Color(0xFF111114),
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
private fun Fuse(
    position: ViewerPosition,
    video: Boolean,
    videoProgress: () -> Float,
    lit: Boolean,
    modifier: Modifier = Modifier,
) {
    if (position.count <= 1 && !video) return
    val description = stringResource(R.string.viewer_position, position.index + 1, position.count)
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
                active && video -> LinearWavyProgressIndicator(
                    progress = videoProgress,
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
            Box(
                Modifier
                    .offset {
                        val fraction = if (video) videoProgress() else 1f
                        val x = (segmentWidth + 4.dp) * position.index + segmentWidth * fraction
                        IntOffset((x - 6.dp).coerceAtLeast(0.dp).roundToPx(), 0)
                    }
                    .align(Alignment.CenterStart)
                    .size(12.dp)
                    .graphicsLayer { alpha = flicker?.value ?: 1f }
                    .background(
                        Brush.radialGradient(listOf(Color.White, Color.White.copy(alpha = 0.5f), Color.Transparent)),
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
 * Shows [file] and calls [onDisplayed] once a frame containing it has been drawn,
 * not merely when decoding finished. Inside the viewer the photo comes from
 * [LocalViewerPhotos], usually decoded before it was needed. Nothing is cached: the
 * decrypted photo must not outlive the screen in Coil's memory or disk cache.
 */
@Composable
private fun DisplayedImage(file: File, description: String, onDisplayed: () -> Unit) {
    val photos = LocalViewerPhotos.current
    // On screen, so kept while it burns away after its plaintext is gone.
    if (photos != null) {
        DisposableEffect(photos, file.path) {
            photos.hold(file.path)
            onDispose { photos.release(file.path) }
        }
    }
    when (val photo = photos?.get(file.path)) {
        is ViewerPhoto.Ready -> {
            FitOverBlur { scale, modifier, describe ->
                Image(
                    bitmap = photo.bitmap,
                    contentDescription = description.takeIf { describe },
                    contentScale = scale,
                    modifier = modifier,
                )
            }
            LaunchedEffect(photo) {
                awaitDrawnFrame()
                onDisplayed()
            }
        }
        // Still decoding: whatever is beneath (the decrypt hero) stays on screen.
        ViewerPhoto.Decoding -> Unit
        ViewerPhoto.Unreadable, null -> LoadedImage(file, description, onDisplayed)
    }
}

/** Loads [file] in place with Coil, uncached (outside the viewer, or when decoding ahead failed). */
@Composable
private fun LoadedImage(file: File, description: String, onDisplayed: () -> Unit) {
    var loaded by remember { mutableStateOf(false) }
    var unreadable by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val request = remember(file) {
        ImageRequest.Builder(context)
            .data(file)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
    }
    FitOverBlur { scale, modifier, describe ->
        AsyncImage(
            model = request,
            contentDescription = description.takeIf { describe },
            contentScale = scale,
            onSuccess = { loaded = true },
            onError = { unreadable = true },
            modifier = modifier,
        )
    }
    // Retry uses this same claimed file while the viewer still holds it.
    val onUnreadable = LocalMediaUnreadable.current
    if (unreadable) LaunchedEffect(Unit) { onUnreadable() }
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
 * ExoPlayer reads the local file directly. When playback pauses for good (headphones
 * unplugged, audio focus lost or refused), a tap plays it again instead of moving on.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun DisplayedVideo(
    file: File,
    description: String,
    onDisplayed: () -> Unit,
    onProgress: (Float) -> Unit,
    createPlayer: (Context) -> Player = WhispPlayer::create,
) {
    val context = LocalContext.current
    val onUnreadable = LocalMediaUnreadable.current
    val player = remember(file) {
        createPlayer(context).apply {
            repeatMode = Player.REPEAT_MODE_ONE
            setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
            prepare()
            playWhenReady = true
        }
    }
    // A brief interruption resumes by itself and leaves playWhenReady on.
    var paused by remember(player) { mutableStateOf(false) }
    DisposableEffect(player) {
        val listener = object : Player.Listener {
            override fun onRenderedFirstFrame() = onDisplayed()

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                paused = !playWhenReady
            }

            override fun onPlayerError(error: androidx.media3.common.PlaybackException) = onUnreadable()
        }
        player.addListener(listener)
        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }
    // Nothing recomposes while stopped, so the player would play on behind the lock screen.
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { player.stop() }
    LaunchedEffect(player) {
        while (true) {
            val duration = player.duration
            if (duration > 0) onProgress((player.currentPosition.toFloat() / duration).coerceIn(0f, 1f))
            delay(50)
        }
    }
    // Wide and landscape windows fit the clip whole (one player, so no blurred copy behind it).
    BoxWithConstraints(Modifier.fillMaxSize()) {
        ContentFrame(
            player = player,
            contentScale = if (isWideViewer(maxWidth, maxHeight)) ContentScale.Fit else ContentScale.Crop,
            modifier = Modifier
                .fillMaxSize()
                // The screen timing out would close the viewer partway through the clip.
                .then(if (paused) Modifier else Modifier.keepScreenOn())
                .semantics { contentDescription = description },
        )
        if (paused) PlayOverlay(onPlay = player::play)
    }
}

/** Covers the whole video, so a tap that misses the icon does not retire the whisp. */
@Composable
private fun PlayOverlay(onPlay: () -> Unit) {
    val label = stringResource(R.string.viewer_play)
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .fillMaxSize()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onPlay,
            )
            .semantics { contentDescription = label },
    ) {
        Icon(
            Icons.Rounded.PlayArrow,
            contentDescription = null,
            tint = Color.White,
            modifier = Modifier
                .size(80.dp)
                .background(Color.Black.copy(alpha = 0.38f), CircleShape)
                .padding(16.dp),
        )
    }
}

/** Wide or landscape: the media is fitted whole instead of cropped to fill. */
fun isWideViewer(width: androidx.compose.ui.unit.Dp, height: androidx.compose.ui.unit.Dp): Boolean =
    width > height || width >= 600.dp

/**
 * Phones crop the media to fill the screen. Wide and landscape windows fit it
 * whole over a blurred, dimmed copy of itself, so nothing is cut off and the
 * edges are never bare. [content] draws the media with the scale and modifier it
 * is given; only the sharp copy is described for TalkBack.
 */
@Composable
fun FitOverBlur(content: @Composable (scale: ContentScale, modifier: Modifier, describe: Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        if (isWideViewer(maxWidth, maxHeight)) {
            content(ContentScale.Crop, Modifier.fillMaxSize().blur(48.dp).drawWithContent { drawContent(); drawRect(Color.Black.copy(alpha = 0.35f)) }, false)
            content(ContentScale.Fit, Modifier.fillMaxSize(), true)
        } else {
            content(ContentScale.Crop, Modifier.fillMaxSize(), true)
        }
    }
}

/** Reports, inside the viewer, that the media on screen cannot be decoded or played. */
val LocalMediaUnreadable = compositionLocalOf<() -> Unit> { {} }


/** The shape spinning behind the sender doubles as the progress indicator. */
@Composable
private fun BoxScope.DecryptingHero(item: ViewerItem?, unknownSender: String, source: String?, turn: () -> Float) {
    val brand = WhispTheme.brand
    val name = item?.senderName ?: unknownSender
    val cookie = MaterialShapes.Cookie9Sided.toShape()
    val opening = stringResource(R.string.viewer_opening, name)
    Box(
        modifier = Modifier
            .align(Alignment.Center)
            // Compiles the burn shader while the wait is visible anyway, so the first
            // burn starts on time (an exact pass-through until then).
            .burnOut({ 0f }, warm = WhispTheme.ambientMotion)
            .semantics(mergeDescendants = true) {
                contentDescription = opening
                liveRegion = LiveRegionMode.Polite
            },
        contentAlignment = Alignment.Center,
    ) {
        // The halo: faint accent light behind the cookie, so the hero glows rather
        // than sits. Faint because the viewer is always dark (spec 3.2).
        Box(
            Modifier
                .size(HeroHalo)
                .background(Brush.radialGradient(listOf(brand.signal.copy(alpha = 0.14f), Color.Transparent))),
        )
        Box(
            Modifier
                .size(132.dp)
                .graphicsLayer { rotationZ = turn() }
                .background(
                    Brush.sweepGradient(listOf(brand.signal, brand.signalLight, brand.signal, brand.signalLight, brand.signal)),
                    cookie,
                ),
        )
        if (item != null) {
            Avatar(
                name = name,
                id = item.senderId,
                imageUrl = item.senderImageUrl,
                size = 96.dp,
                modifier = Modifier
                    .sharedAvatar(source)
                    .testTag(DECRYPT_FACE_TAG),
            )
        }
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
    bloomIn: Boolean,
    burn: () -> Float,
    onDisplayed: () -> Unit,
    onProgress: (Float) -> Unit,
    /** The media is fully open: the bloom finished, or there was none. */
    onSettled: () -> Unit,
    /** Shown under the media until it first draws: the decrypt hero. */
    waiting: @Composable BoxScope.() -> Unit,
) {
    val file = File(whisp.plaintextPath)
    var drawn by remember { mutableStateOf(false) }
    var settled by remember { mutableStateOf(false) }
    // Under the media until it has drawn and, blooming, has covered it.
    if (!drawn || !settled) waiting()
    val ambient = WhispTheme.ambientMotion && bloomIn
    val haptics = rememberWhispHaptics()
    val bloom = remember { Animatable(if (ambient) 0f else 1f) }
    val morph = remember { Morph(MaterialShapes.Cookie9Sided, MaterialShapes.Circle) }
    val slow = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    var revealed by remember { mutableStateOf(!ambient) }
    val reveal = {
        drawn = true
        if (!revealed) {
            revealed = true
            haptics.confirm()
        }
        onDisplayed()
    }
    LaunchedEffect(revealed) {
        if (!revealed) return@LaunchedEffect
        if (bloom.value < 1f) bloom.animateTo(1f, slow)
        settled = true
        onSettled()
    }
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
            .burnOut(burn, shader = whisp.mediaKind == MediaKind.PHOTO, warm = WhispTheme.ambientMotion)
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
    failure: ViewerUiState.Failed,
    onRetry: () -> Unit,
    onNext: () -> Unit,
    onReply: (() -> Unit)?,
) {
    val error = failure.error
    val reason = (error as? UiError.Failure)?.reason
    val downloadFailed = failure.canSkipForNow && (error == UiError.Offline || reason == FailureReason.OFFLINE)
    val alreadyOpened = reason == FailureReason.ALREADY_VIEWED
    ProblemPane(
        icon = if (alreadyOpened) Icons.Rounded.LocalFireDepartment else error.icon(),
        title = stringResource(
            when {
                downloadFailed -> R.string.viewer_download_failed
                alreadyOpened -> R.string.viewer_already_opened
                reason == FailureReason.SENT_BEFORE_DEVICE -> R.string.viewer_sent_before_device
                else -> R.string.viewer_failed
            },
        ),
        body = when {
            downloadFailed -> stringResource(R.string.viewer_download_failed_body)
            alreadyOpened -> stringResource(R.string.viewer_already_opened_body)
            // Core text is diagnostic (logged by the view model), like Expo's FailureCopy.open.
            error is UiError.Problem -> stringResource(R.string.failure_open)
            else -> error.message()
        },
        retryable = error.retryable,
        isLast = failure.position.isLast,
        skipForNow = failure.canSkipForNow,
        onRetry = onRetry,
        onNext = onNext,
        onReply = onReply,
    )
}

/** A whisp the viewer cannot show: [title] and [body], Try again when [retryable], then Next or Close, and Reply. */
@Composable
private fun BoxScope.ProblemPane(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    body: String,
    retryable: Boolean,
    isLast: Boolean,
    skipForNow: Boolean = false,
    onRetry: () -> Unit,
    onNext: () -> Unit,
    onReply: (() -> Unit)?,
) {
    androidx.compose.runtime.CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides Color.White) {
    StatusPane(
        icon = icon,
        title = title,
        body = body,
        actionLabel = if (retryable) stringResource(R.string.action_try_again) else null,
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
                    Text(stringResource(when {
                        isLast -> R.string.viewer_close
                        skipForNow -> R.string.viewer_skip_for_now
                        else -> R.string.viewer_next
                    }))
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


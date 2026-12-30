package whisp.chat.feature.camera

import androidx.compose.material3.Button
import androidx.compose.animation.EnterTransition
import androidx.camera.core.ImageCapture
import android.view.WindowManager
import android.os.Looper
import android.os.Handler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.input.pointer.pointerInput
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.view.PreviewView
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material.icons.rounded.GroupAdd
import androidx.compose.material3.LoadingIndicator
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.stateDescription
import whisp.chat.feature.send.SendFace
import whisp.chat.feature.send.SentBurst
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.produceState
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import whisp.chat.ui.theme.LocalReduceMotion
import whisp.chat.dev.DemoMode
import whisp.chat.feature.camera.editor.EmoteTrash
import whisp.chat.feature.camera.editor.ReviewDecorations
import whisp.chat.feature.camera.editor.RadialReviewTools
import whisp.chat.feature.camera.editor.ReviewRecipient
import whisp.chat.feature.camera.editor.EmoteButton
import whisp.chat.feature.camera.editor.DeleteText
import whisp.chat.feature.camera.editor.TextStyles
import whisp.chat.ui.theme.WhispDarkScope
import whisp.chat.ui.theme.WhispTheme
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PersonAdd
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.NoPhotography
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.VerticalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.onClick
import androidx.compose.material3.ButtonDefaults
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.ui.compose.ContentFrame
import coil3.compose.AsyncImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import whisp.chat.R
import whisp.chat.core.Account
import whisp.chat.core.MediaKind
import whisp.chat.feature.send.SendNotice
import whisp.chat.feature.send.SendSheetContent
import whisp.chat.feature.send.SendSheetThumbnailSize
import whisp.chat.feature.send.SendStatus
import whisp.chat.feature.send.SendTarget
import whisp.chat.feature.send.TermsDialog
import whisp.chat.feature.viewer.ViewerItem
import whisp.chat.media.ReviewOverlay
import whisp.chat.media.VideoPoster
import whisp.chat.media.WhispPlayer
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.WhispHaptics
import whisp.chat.ui.components.rememberWhispHaptics
import whisp.chat.ui.app.LocalNavigationBarSpace
import whisp.chat.ui.app.CameraLiveEffect
import whisp.chat.ui.app.InViewEffect
import whisp.chat.ui.app.LocalCameraLive
import whisp.chat.ui.app.LocalPageInView
import whisp.chat.ui.components.StatusPane
import java.io.File

/** Everything the camera screen can ask for. Defaults make previews terse. */
data class CameraActions(
    val onTap: () -> Unit = {},
    val onHoldStart: () -> Unit = {},
    val onHoldEnd: () -> Unit = {},
    val onFlipLens: () -> Unit = {},
    val onCycleFlash: () -> Unit = {},
    val onOpenFriends: () -> Unit = {},
    /** The hearth pill: every unread whisp, direct and group, or Friends when none can be listed. */
    val onOpenHearth: () -> Unit = {},
    val onZoom: (Float) -> Unit = {},
    /** The empty send sheet's Add friends. */
    val onAddFriends: () -> Unit = {},
    /** The photo has someone's whisp code: Add friends with that username. */
    val onAddFriend: (String) -> Unit = {},
    val onCancel: (() -> Unit)? = null,
    val onClearTarget: () -> Unit = {},
    val onDiscard: () -> Unit = {},
    val onSave: () -> Unit = {},
    val onMarkup: (CapturedMedia, Markup) -> Unit = { _, _ -> },
    val captions: CaptionActions = CaptionActions(),
    /** The review viewport's width / height, which crops the media. */
    val onCaptionViewport: (Float) -> Unit = {},
    val onQueryChange: (String) -> Unit = {},
    val onToggleFriend: (String) -> Unit = {},
    val onToggleGroup: (String) -> Unit = {},
    val onRetryFriends: () -> Unit = {},
    val onSend: () -> Unit = {},
    val onAcceptTerms: () -> Unit = {},
    val onDismissTerms: () -> Unit = {},
    /** The send was refused because the account could not be verified. */
    val onSignOut: () -> Unit = {},
    /** Recording: the finger slid [Float] of a full drag up from the shutter. */
    val onDragZoom: (Float) -> Unit = {},
    /** The camera couldn't start: bind it again. */
    val onRetryCamera: () -> Unit = {},
)

/** How long the front flash shows before the exposure. */
private const val SCREEN_FLASH_SETTLE_MS = 150L

/** Longest hold-to-record take. */
private const val MAX_RECORDING_MS = 60_000L

/** Expo stops early holds after half a second so a quick press still yields a clip. */
private const val MIN_RECORDING_MS = 500L

/**
 * The camera shared by the signed-in screens, or null for a camera of the screen's own
 * (previews and tests).
 */
val LocalCameraController = staticCompositionLocalOf<CameraController?> { null }

@Composable
fun CameraRoute(
    viewModel: CameraViewModel,
    account: Account,
    /** Background send results, shown here while the camera is on screen. */
    sendNotices: Flow<SendNotice>,
    /** No waiting whisp could be listed: the hearth pill goes to Friends. */
    onOpenFriends: () -> Unit,
    onManualSave: () -> Unit = {},
    /** Opens the viewer on every unread whisp, direct and group, oldest first (the hearth pill). */
    onOpenWhisps: (List<ViewerItem>) -> Unit = {},
    /** The empty send sheet's Add friends. */
    onAddFriends: () -> Unit = {},
    /** The photo has someone's whisp code: Add friends with that username. */
    onAddFriend: (String) -> Unit = {},
    /** The camera last used, and where to remember a switch. */
    initialLens: Lens = Lens.Back,
    onLensChange: (Lens) -> Unit = {},
    /** Whether a capture is under review (the Expo app's Media screen), for screen analytics. */
    onReviewingChange: (Boolean) -> Unit = {},
    /** Recording or reviewing: the navigation bar steps aside. */
    onImmersiveChange: (Boolean) -> Unit = {},
    onCancel: (() -> Unit)? = null,
    covered: Boolean = false,
) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    fun hasPermission() =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
    var granted by remember { mutableStateOf(hasPermission()) }
    // The permission can be granted in Settings while this screen is in the background.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { granted = hasPermission() }
    var permanentlyDenied by rememberSaveable { mutableStateOf(false) }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { result ->
        granted = result
        // After a denial Android asks for a rationale while it would still show its
        // dialog; once it stops asking, only Settings can grant the permission.
        permanentlyDenied = !result && activity != null &&
            !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
    }
    val stage by viewModel.stage.collectAsStateWithLifecycle()
    val reviewing = stage is CaptureStage.Review
    LaunchedEffect(reviewing) { onReviewingChange(reviewing) }
    val hearth by viewModel.hearth.collectAsStateWithLifecycle()
    val haptics = rememberWhispHaptics()
    // Visibility (LocalPageInView, LocalCameraLive) is read only in small leaves below,
    // so a swipe never composes this route again.
    HearthArrivalTap(hearth.count, haptics)
    val target by viewModel.target.collectAsStateWithLifecycle()
    val shared = LocalCameraController.current
    val controller = shared ?: remember { CameraController(context.applicationContext) }
    // Debug builds with demo media: real photos and clips stand in for CameraX.
    val demo = remember { DemoMode.camera(context.applicationContext) }
    val cameraAvailability by controller.availability.collectAsStateWithLifecycle()
    val availability = if (demo != null) CameraAvailability.Ready else cameraAvailability
    val zoom by controller.zoom.collectAsStateWithLifecycle()
    // Pinching across half ratios ticks, like detents.
    var lastZoomStep by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(zoom?.ratio) {
        val step = zoom?.ratio?.let { kotlin.math.floor(it * 2f).toInt() }
        // Released (or not open yet): the next camera starts fresh, without a tick.
        if (step != null && lastZoomStep != null && step != lastZoomStep) haptics.frequentTick()
        lastZoomStep = step
    }
    var lens by rememberSaveable { mutableStateOf(initialLens) }
    var flash by rememberSaveable { mutableStateOf(FlashMode.Off) }
    var shutter by remember { mutableStateOf<ShutterState>(ShutterState.Idle) }
    // Recording progress lives apart from [shutter]: only the ring and the timer read
    // it, so its ~30 Hz updates never recompose the camera screen.
    val recordingProgress = remember { mutableFloatStateOf(0f) }
    val immersive = reviewing || shutter is ShutterState.Recording
    LaunchedEffect(immersive) { onImmersiveChange(immersive) }
    DisposableEffect(Unit) { onDispose { onImmersiveChange(false) } }
    var recordingJob by remember { mutableStateOf<Job?>(null) }
    var recordingStartedAt by remember { mutableStateOf(0L) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    // The hearth pill is listing group whisps to open: a second tap waits for it.
    var openingHearth by remember { mutableStateOf(false) }
    LaunchedEffect(openingHearth, covered) {
        if (!openingHearth) return@LaunchedEffect
        if (!covered) {
            val whisps = viewModel.hearthWhisps(hearth)
            if (!isActive) return@LaunchedEffect
            if (whisps.isNotEmpty()) onOpenWhisps(whisps) else onOpenFriends()
        }
        openingHearth = false
    }
    val snackbar = remember { SnackbarHostState() }

    var bindAttempt by remember { mutableStateOf(0) }
    // Only while live: the page is composed beside the others before it is seen.
    if (!covered && granted && demo == null) {
        CameraLiveEffect(lens, lifecycleOwner, bindAttempt) { controller.bind(lifecycleOwner, lens) }
    }
    val hasFlash by controller.hasFlash.collectAsStateWithLifecycle()
    // The zoom when this take began: dragging up zooms from there.
    var recordingZoomFrom by remember { mutableStateOf(1f) }
    LaunchedEffect(flash) { controller.setFlash(flash) }
    val messages = cameraMessageText()
    val routeHaptics = rememberWhispHaptics()
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { message ->
            when (message) {
                CameraMessage.Saved -> routeHaptics.confirm()
                CameraMessage.AutoSaveFailed, CameraMessage.SaveFailed, CameraMessage.CaptureFailed, CameraMessage.PreparationFailed -> routeHaptics.reject()
                // Queued sends confirm on the button that sent them.
                is CameraMessage.Queued, is CameraMessage.QueuedToGroup -> Unit
            }
            val tone = when (message) {
                is CameraMessage.Queued, is CameraMessage.QueuedToGroup -> CameraNotice.Tone.Sending
                CameraMessage.Saved -> CameraNotice.Tone.Done
                CameraMessage.AutoSaveFailed, CameraMessage.SaveFailed, CameraMessage.CaptureFailed, CameraMessage.PreparationFailed -> CameraNotice.Tone.Problem
            }
            snackbar.showSnackbar(CameraNotice(messages(message), tone))
        }
    }
    val resources = LocalResources.current
    // Off screen, Friends (or whichever page is in front) shows them.
    InViewEffect(sendNotices) {
        sendNotices.collect { notice ->
            routeHaptics.reject()
            snackbar.showSnackbar(CameraNotice(notice.message(resources), CameraNotice.Tone.Problem))
        }
    }
    fun discard() {
        viewModel.discard()
        if (viewModel.stage.value == CaptureStage.Viewfinder) onCancel?.invoke()
    }
    BackHandler(enabled = (reviewing || onCancel != null) && LocalPageInView.current) {
        val review = stage as? CaptureStage.Review
        when {
            review?.captions?.editingId != null -> viewModel.finishCaption()
            review != null -> discard()
            shutter == ShutterState.Idle -> onCancel?.invoke()
        }
    }

    if (!granted && demo == null) {
        CameraPermissionScreen(
            permanentlyDenied = permanentlyDenied,
            onCancel = onCancel,
            onRequest = { permission.launch(Manifest.permission.CAMERA) },
            onOpenSettings = {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                )
            },
        )
        return
    }

    val takePhoto = {
        if (shutter == ShutterState.Idle) {
            shutter = ShutterState.Capturing
            scope.launch {
                val file = viewModel.newCaptureFile(MediaKind.PHOTO)
                if (demo?.capture(file) ?: controller.capture(file)) {
                    haptics.confirm()
                    viewModel.onCaptured(file, MediaKind.PHOTO)
                } else {
                    haptics.reject()
                    viewModel.onCaptureFailed(file)
                }
                shutter = ShutterState.Idle
            }
        }
    }
    // Front flash: CameraX asks for a white, full-brightness screen around the exposure.
    var screenFlashOn by remember { mutableStateOf(false) }
    val window = activity?.window
    DisposableEffect(controller, window) {
        val main = Handler(Looper.getMainLooper())
        var previousBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        fun setBrightness(value: Float) {
            window?.let { it.attributes = it.attributes.apply { screenBrightness = value } }
        }
        controller.setScreenFlash(
            object : ImageCapture.ScreenFlash {
                override fun apply(expirationTimeMillis: Long, listener: ImageCapture.ScreenFlashListener) {
                    previousBrightness = window?.attributes?.screenBrightness ?: previousBrightness
                    screenFlashOn = true
                    setBrightness(WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_FULL)
                    // Let the overlay and brightness reach the display first, as on iOS.
                    main.postDelayed({ listener.onCompleted() }, SCREEN_FLASH_SETTLE_MS)
                }

                override fun clear() {
                    screenFlashOn = false
                    setBrightness(previousBrightness)
                }
            },
        )
        onDispose {
            controller.setScreenFlash(null)
            screenFlashOn = false
            setBrightness(previousBrightness)
        }
    }

    val currentTakePhoto by rememberUpdatedState(takePhoto)
    if (!covered && stage is CaptureStage.Viewfinder && availability == CameraAvailability.Ready) {
        InViewEffect(Unit) { VolumeShutter.listen { currentTakePhoto() } }
    }
    // A whisp code in view, read only while the viewfinder is idle on screen and the app is in front.
    var scannedCode by remember { mutableStateOf<String?>(null) }
    ViewfinderCodes(
        enabled = !covered && demo == null && stage is CaptureStage.Viewfinder && availability == CameraAvailability.Ready &&
            shutter == ShutterState.Idle,
        onCode = { scannedCode = it },
    )
    val viewfinderCode = scannedCode?.takeIf { it != account.discordUsername }
    LaunchedEffect(viewfinderCode != null) { if (viewfinderCode != null) haptics.contextClick() }
    Box(Modifier.fillMaxSize()) {
    CameraScreen(
        stage = stage,
        account = account,
        viewfinderCode = viewfinderCode,
        target = target,
        hearth = hearth,
        zoom = zoom,
        lens = lens,
        flash = flash,
        flashAvailable = demo != null || hasFlash,
        availability = availability,
        shutter = shutter,
        recordingProgress = { recordingProgress.floatValue },
        snackbarHostState = snackbar,
        actions = CameraActions(
            onTap = takePhoto,
            onHoldStart = {
                if (shutter == ShutterState.Idle) {
                    haptics.longPress()
                    recordingProgress.floatValue = 0f
                    shutter = ShutterState.Recording(0f)
                    recordingZoomFrom = zoom?.ratio ?: 1f
                    recordingStartedAt = System.currentTimeMillis()
                    val file = viewModel.newCaptureFile(MediaKind.VIDEO)
                    val ticker = scope.launch {
                        var lastTen = 0L
                        while (isActive) {
                            val elapsed = System.currentTimeMillis() - recordingStartedAt
                            // A tick every 10 s, felt with the ring's progress; a reject at the limit.
                            val ten = elapsed / 10_000
                            if (ten > lastTen) {
                                lastTen = ten
                                if (elapsed >= MAX_RECORDING_MS) haptics.reject() else haptics.tick()
                            }
                            recordingProgress.floatValue = (elapsed.toFloat() / MAX_RECORDING_MS).coerceAtMost(1f)
                            delay(32)
                        }
                    }
                    recordingJob = scope.launch {
                        val result = demo?.record(file, MAX_RECORDING_MS) ?: controller.record(file, MAX_RECORDING_MS)
                        ticker.cancel()
                        shutter = ShutterState.Idle
                        recordingJob = null
                        when (result) {
                            RecordingResult.Saved -> viewModel.onCaptured(file, MediaKind.VIDEO)
                            RecordingResult.Failed -> viewModel.onCaptureFailed(file)
                        }
                    }
                }
            },
            onHoldEnd = {
                if (recordingJob != null) {
                    haptics.gestureEnd()
                    scope.launch {
                        val elapsed = System.currentTimeMillis() - recordingStartedAt
                        if (elapsed < MIN_RECORDING_MS) delay(MIN_RECORDING_MS - elapsed)
                        if (demo != null) demo.stopRecording() else controller.stopRecording()
                    }
                }
            },
            onFlipLens = {
                if (recordingJob == null) {
                    lens = if (lens == Lens.Back) Lens.Front else Lens.Back
                    onLensChange(lens)
                }
            },
            onCycleFlash = { flash = flash.next() },
            onOpenFriends = onOpenFriends,
            onOpenHearth = { openingHearth = true },
            onZoom = { stop ->
                haptics.tick()
                controller.setZoom(stop)
            },
            onDragZoom = { fraction -> zoom?.let { controller.setZoom(it.dragged(recordingZoomFrom, fraction)) } },
            onRetryCamera = { bindAttempt++ },
            onAddFriends = onAddFriends,
            onAddFriend = onAddFriend,
            onClearTarget = viewModel::forgetTarget,
            onCancel = onCancel,
            onDiscard = ::discard,
            onSave = {
                viewModel.save()
                onManualSave()
            },
            onMarkup = viewModel::setMarkup,
            captions = CaptionActions(
                onAdd = viewModel::addCaption,
                onEdit = viewModel::editCaption,
                onText = viewModel::setCaptionText,
                onMove = viewModel::moveCaption,
                onStyle = viewModel::styleCaption,
                onDone = viewModel::finishCaption,
            ),
            onCaptionViewport = viewModel::setCaptionViewport,
            onQueryChange = viewModel::setQuery,
            onToggleFriend = viewModel::toggle,
            onToggleGroup = viewModel::toggleGroup,
            onRetryFriends = viewModel::loadFriends,
            onSend = viewModel::send,
            onAcceptTerms = viewModel::acceptTerms,
            onDismissTerms = viewModel::dismissTerms,
            onSignOut = viewModel::signOut,
        ),
        viewfinder = {
            // Nothing runs behind the chrome until the page is live (LocalCameraLive).
            if (!covered && LocalCameraLive.current) demo?.Viewfinder(Modifier.fillMaxSize())
            if (!covered && demo == null && LocalCameraLive.current) {
                // CameraX's PreviewView, not CameraXViewfinder: its SurfaceView holds the
                // frames, so the viewfinder can be copied for whisp codes (ViewfinderCodes.kt).
                // CameraXViewfinder draws into a child SurfaceControl that PixelCopy can't read.
                val previewView = remember {
                    PreviewView(context).apply {
                        implementationMode = PreviewView.ImplementationMode.PERFORMANCE
                        scaleType = PreviewView.ScaleType.FILL_CENTER
                    }
                }
                DisposableEffect(controller, previewView) {
                    val surface = previewView.surfaceProvider
                    controller.attachViewfinder(surface)
                    onDispose { controller.detachViewfinder(surface) }
                }
                Box(Modifier.fillMaxSize()) {
                    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
                    Box(
                        Modifier
                            .matchParentSize()
                            // Expo: tap to focus, double-tap to switch cameras, pinch to zoom.
                            .pointerInput(controller) {
                                detectTapGestures(
                                    onTap = { offset ->
                                        controller.focus(previewView.meteringPointFactory.createPoint(offset.x, offset.y))
                                    },
                                    onDoubleTap = {
                                        if (recordingJob == null) {
                                            lens = if (lens == Lens.Back) Lens.Front else Lens.Back
                                            onLensChange(lens)
                                        }
                                    },
                                )
                            }
                            // Pinch only: one-finger drags are left for the home pager's swipe
                            // (detectTransformGestures also takes them, as a pan).
                            .pointerInput(controller) {
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    do {
                                        val event = awaitPointerEvent()
                                        if (event.changes.count { it.pressed } >= 2) {
                                            val zoom = event.calculateZoom()
                                            if (zoom != 1f) controller.zoomBy(zoom)
                                            event.changes.forEach { if (it.positionChanged()) it.consume() }
                                        }
                                    } while (event.changes.any { it.pressed })
                                }
                            },
                    )
                }
            }
        },
    )
        if (screenFlashOn) Box(Modifier.fillMaxSize().background(Color.White))
    }
}

/** A new whisp landed while the camera is on screen: a light tap with the pill's change. */
@Composable
private fun HearthArrivalTap(count: Int, haptics: WhispHaptics) {
    val inView by rememberUpdatedState(LocalPageInView.current)
    var last by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(count) {
        val previous = last
        if (previous != null && count > previous && inView) haptics.contextClick()
        last = count
    }
}

@Composable
private fun cameraMessageText(): (CameraMessage) -> String {
    val resources = LocalResources.current
    return { message ->
        when (message) {
            // "Sending to maya", "Sending to maya and theo", "Sending to maya and 2 others".
            is CameraMessage.Queued -> if (DemoMode.previewReceipts) {
                resources.getString(R.string.demo_send)
            } else when (val count = message.names.size) {
                0 -> resources.getQuantityString(R.plurals.send_queued, 0, 0)
                1 -> resources.getString(R.string.send_queued_group, message.names[0])
                2 -> resources.getString(R.string.send_queued_two, message.names[0], message.names[1])
                else -> resources.getQuantityString(R.plurals.send_queued_more, count - 1, message.names[0], count - 1)
            }
            is CameraMessage.QueuedToGroup -> resources.getString(R.string.send_queued_group, message.name)
            CameraMessage.CaptureFailed -> resources.getString(R.string.camera_capture_failed)
            CameraMessage.PreparationFailed -> resources.getString(R.string.review_prepare_failed)
            CameraMessage.Saved -> resources.getString(R.string.review_saved)
            CameraMessage.AutoSaveFailed -> resources.getString(R.string.auto_save_failed)
            CameraMessage.SaveFailed -> resources.getString(R.string.review_save_failed)
        }
    }
}

@Composable
fun CameraScreen(
    stage: CaptureStage,
    account: Account,
    target: SendTarget?,
    hearth: Hearth,
    lens: Lens,
    flash: FlashMode,
    availability: CameraAvailability,
    shutter: ShutterState,
    snackbarHostState: SnackbarHostState,
    actions: CameraActions,
    /** Live recording progress, read only by the ring and timer; tests and previews use [shutter]'s. */
    recordingProgress: () -> Float = { (shutter as? ShutterState.Recording)?.progress ?: 0f },
    viewfinder: @Composable () -> Unit,
    reviewMedia: @Composable (CapturedMedia) -> Unit = { media -> ReviewMedia(media) },
    zoom: ZoomState? = null,
    /** The send sheet's thumbnail of the capture (a test can pass a stand-in). */
    captureThumbnail: @Composable (media: CapturedMedia, poster: VideoPosterState) -> Unit = { media, poster ->
        CaptureThumbnail(media, poster)
    },
    /** Starts with the send sheet open (screenshots). */
    initialSheetOpen: Boolean = false,
    /** The username of a whisp code in the viewfinder. */
    viewfinderCode: String? = null,
    /** The lens can flash (a flash unit, or the screen in front); otherwise the flash button hides. */
    flashAvailable: Boolean = true,
) = WhispDarkScope {
    var sheetOpen by rememberSaveable { mutableStateOf(initialSheetOpen) }
    // A send straight from the review's button (a target was set): its check shows on the button.
    var fabSent by remember { mutableStateOf(false) }
    var discarding by remember { mutableStateOf(false) }
    var lastReview by remember { mutableStateOf(stage as? CaptureStage.Review) }
    val review = stage as? CaptureStage.Review
    if (review != null) lastReview = review
    LaunchedEffect(review != null) { if (review != null) discarding = false }
    val motion = MaterialTheme.motionScheme
    val reduceMotion = LocalReduceMotion.current
    val haptics = rememberWhispHaptics()
    val notice = snackbarHostState.currentSnackbarData?.visuals
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        SharedTransitionLayout {
            AnimatedContent(
                targetState = review != null || fabSent,
                transitionSpec = {
                    val leavingReview = initialState && !targetState
                    when {
                        // Your own capture, thrown away: it just goes, the viewfinder is there at once.
                        leavingReview && discarding -> EnterTransition.None togetherWith ExitTransition.None
                        else -> fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut()
                    }
                },
                label = "camera-stage",
            ) { reviewing ->
                val primaryCta = if (reduceMotion) {
                    Modifier
                } else {
                    Modifier.sharedBounds(rememberSharedContentState(PRIMARY_CTA), this@AnimatedContent)
                }
                val doneLabel = stringResource(R.string.caption_done)
                val shown = lastReview
                if (reviewing && shown != null) {
                    // Only review reads the constraints (its crop and arc): the viewfinder
                    // composes with the page rather than in a measure-time subcomposition.
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                            var arcExpanded by remember(shown.media) { mutableStateOf(true) }
                            var drawing by remember(shown.media) { mutableStateOf(false) }
                            // Keep the last reviewed crop when the picker or a dialog
                            // covers the camera, including during window resizes.
                            if (!sheetOpen && !shown.picker.busy && shown.picker.send !is SendStatus.TermsRequired) {
                                val aspect = constraints.maxWidth.toFloat() / constraints.maxHeight
                                LaunchedEffect(shown.media, aspect) { actions.onCaptionViewport(aspect) }
                            }
                            val editingCaption = shown.captions.editingId != null
                            val trash = remember(shown.media) { EmoteTrash() }
                            key(shown.media) {
                                ReviewDecorations(shown, actions, trash, enabled = !drawing && !editingCaption && !shown.picker.busy) { preview ->
                                    MarkupCanvas(
                                        markup = preview.markup,
                                        editing = drawing,
                                        onChange = { actions.onMarkup(shown.media, it) },
                                        onDone = { drawing = false },
                                        media = {
                                            reviewMedia(shown.media)
                                            ScrimEdges()
                                        },
                                        captions = {
                                            // The shell consumes the navigation bar, but review extends behind it.
                                            val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
                                            Column(
                                                Modifier.fillMaxSize().then(
                                                    if (editingCaption) Modifier.padding(bottom.asPaddingValues()).consumeWindowInsets(bottom)
                                                    else Modifier,
                                                ),
                                                horizontalAlignment = Alignment.CenterHorizontally,
                                            ) {
                                                CaptionOverlay(preview.captions, actions.captions, Modifier.weight(1f))
                                                if (editingCaption) {
                                                    shown.captions.items.find { it.id == shown.captions.editingId }?.let {
                                                        TextStyles(it, actions.captions)
                                                    }
                                                }
                                            }
                                        },
                                    )
                                }
                            }
                            shown.captions.editingId?.let { id ->
                                DeleteText(id, actions.captions, Modifier.align(Alignment.TopStart).safeDrawingPadding()
                                    .padding(top = 8.dp, start = 16.dp))
                            }
                            // The compact arc has its own Done below the tools and on the keyboard.
                            val captionArc = LocalReviewLayout.current == ReviewLayout.Arc && maxWidth - 16.dp < 588.dp
                            AnimatedVisibility(
                                visible = editingCaption && !captionArc,
                                enter = fadeIn(),
                                exit = fadeOut(),
                                modifier = Modifier
                                    .align(Alignment.TopEnd)
                                    .safeDrawingPadding()
                                    .padding(top = 8.dp, end = 16.dp),
                            ) {
                                Button(
                                    onClick = actions.captions.onDone,
                                    shapes = ButtonDefaults.shapes(),
                                    colors = ButtonDefaults.buttonColors(containerColor = Color.White, contentColor = Color.Black),
                                    modifier = Modifier.semantics { contentDescription = doneLabel },
                                ) { Text(stringResource(R.string.action_done)) }
                            }
                            // The target is cleared once queued; the button keeps its name while it confirms.
                            var shownTarget by remember { mutableStateOf(target) }
                            if (target != null) shownTarget = target
                            if (!drawing && !editingCaption && trash.phase == EmoteTrash.Phase.Hidden) ReviewControls(
                                target = shownTarget,
                                discard = {
                                    DiscardButton(shown.media.kind) {
                                        discarding = true
                                        actions.onDiscard()
                                    }
                                },
                                onText = { actions.captions.onAdd(null) },
                                onDraw = { drawing = true },
                                onEmote = { actions.onMarkup(shown.media, shown.markup.edit(shown.markup.marks + it)) },
                                onSave = actions.onSave,
                                gallerySave = shown.gallerySave,
                                arcExpanded = arcExpanded,
                                onToggleArc = { arcExpanded = !arcExpanded },
                                showTools = !shown.picker.busy && !fabSent,
                                send = when {
                                    fabSent -> SendFace.Sent
                                    shown.picker.busy && !sheetOpen -> SendFace.Busy
                                    else -> SendFace.Label
                                },
                                // Your own code needs no Add.
                                friendCode = shown.friendCode?.takeIf { it != account.discordUsername },
                                onAddFriend = actions.onAddFriend,
                                onSend = {
                                    actions.captions.onDone()
                                    // Addressed (spec 5.5): the button sends; the sheet is for choosing.
                                    if (target != null) actions.onSend() else sheetOpen = true
                                },
                                onChoose = { sheetOpen = true },
                                onClearTarget = {
                                    shownTarget = null
                                    actions.onClearTarget()
                                },
                                fabModifier = primaryCta.onGloballyPositioned(trash::placeSend),
                            )
                    }
                } else {
                    Box(Modifier.fillMaxSize()) {
                            viewfinder()
                            CameraUnavailable(availability, actions.onRetryCamera)
                            ScrimEdges()
                            ViewfinderControls(
                                target = target,
                                friendCode = viewfinderCode,
                                hearth = hearth,
                                notice = notice,
                                zoom = zoom,
                                lens = lens,
                                flash = flash.takeIf { flashAvailable },
                                shutter = shutter,
                                recordingProgress = recordingProgress,
                                ready = availability == CameraAvailability.Ready,
                                actions = actions,
                                shutterModifier = primaryCta,
                            )
                    }
                }
            }
        }
        // Spec 13.2: notices sit at the top, never at the bottom by the shutter and Send.
        // In review one drops in at the top center; otherwise it takes the hearth's place.
        var reviewNotice by remember { mutableStateOf(notice) }
        if (notice != null) reviewNotice = notice
        AnimatedVisibility(
            visible = review != null && notice != null,
            enter = slideInVertically(motion.defaultSpatialSpec()) { -it } + fadeIn(motion.defaultEffectsSpec()),
            exit = slideOutVertically(motion.defaultSpatialSpec()) { -it } + fadeOut(motion.fastEffectsSpec()),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .safeDrawingPadding()
                .padding(horizontal = 24.dp, vertical = 8.dp)
                .padding(top = 76.dp),
        ) {
            reviewNotice?.let { NoticePill(it) }
        }
        // Times the notices shown above (it draws nothing itself). Its clock starts only
        // once the send sheet is gone, so a notice raised as it closes gets its full time,
        // and restarts after recording, which hides notices.
        if (!sheetOpen && shutter !is ShutterState.Recording) SnackbarHost(hostState = snackbarHostState, snackbar = {})
    }

    // After a send, the button that sent it holds a check burst for a beat: the
    // sheet's CTA then the sheet slides away, or the review's own button.
    var sentFlash by remember { mutableStateOf(false) }
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    LaunchedEffect(review == null) {
        if (review != null) return@LaunchedEffect
        try {
            if (lastReview?.picker?.busy == true) {
                if (sheetOpen) sentFlash = true else fabSent = true
                haptics.confirm()
                delay(SEND_CONFIRM_MS)
                if (sentFlash) sheetState.hide()
            }
        } finally {
            // However the beat ends (a new capture cancels it, a drag interrupts the
            // hide), the sheet goes and nothing is left showing "Sent".
            sentFlash = false
            fabSent = false
            sheetOpen = false
        }
    }
    // A direct send the server turned away, or that failed: the sheet says why.
    val refusal = review?.picker?.send
    LaunchedEffect(refusal) {
        if (refusal is SendStatus.Refused || refusal is SendStatus.Failed) sheetOpen = true
    }
    val gate = review?.picker?.send as? SendStatus.TermsRequired
    if (gate != null && !sheetOpen) {
        TermsDialog(terms = gate, onAccept = actions.onAcceptTerms, onDismiss = actions.onDismissTerms)
    }
    val sheet = review ?: lastReview.takeIf { sentFlash }
    // A video's first frame is read as its review starts, so the send sheet's thumbnail is
    // there when the sheet opens (reading it can take seconds while the review plays it).
    val poster = rememberVideoPoster(lastReview?.media)
    if (sheet != null && sheetOpen) {
        ModalBottomSheet(
            onDismissRequest = { if (!sheet.picker.busy && !sentFlash) sheetOpen = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(Modifier.fillMaxHeight(0.92f)) {
                SendSheetContent(
                    picker = sheet.picker,
                    onQueryChange = actions.onQueryChange,
                    onToggle = actions.onToggleFriend,
                    onToggleGroup = actions.onToggleGroup,
                    onRetryFriends = actions.onRetryFriends,
                    onSend = actions.onSend,
                    sent = sentFlash,
                    thumbnail = {
                        ReviewThumbnail(sheet) { captureThumbnail(sheet.media, poster) }
                    },
                    onAddFriends = {
                        sheetOpen = false
                        actions.onAddFriends()
                    },
                    onSignOut = actions.onSignOut,
                )
            }
        }
        val terms = sheet.picker.send as? SendStatus.TermsRequired
        if (terms != null) {
            TermsDialog(terms = terms, onAccept = actions.onAcceptTerms, onDismiss = actions.onDismissTerms)
        }
    }
}

/** Shared-bounds key: the shutter becomes the send button in review. */
private const val PRIMARY_CTA = "primary-cta"

/** How long a send button's check burst holds before the sheet or review goes. */
private const val SEND_CONFIRM_MS = 600L

/** The capture under review: the photo, or the video looping with sound. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
fun ReviewMedia(media: CapturedMedia) {
    when (media.kind) {
        MediaKind.PHOTO -> AsyncImage(
            model = media.file,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        MediaKind.VIDEO -> {
            val context = LocalContext.current
            val player = remember(media.file) {
                WhispPlayer.create(context).apply {
                    repeatMode = Player.REPEAT_MODE_ONE
                    setMediaItem(MediaItem.fromUri(Uri.fromFile(media.file)))
                    prepare()
                    playWhenReady = true
                }
            }
            DisposableEffect(player) { onDispose { player.release() } }
            LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) { player.pause() }
            LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { player.play() }
            ContentFrame(player = player, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/** Soft top and bottom gradients so white controls read on any scene. */
@Composable
private fun BoxScope.ScrimEdges() {
    Box(
        Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .fillMaxHeight(0.22f)
            .background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.45f), Color.Transparent))),
    )
    Box(
        Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .fillMaxHeight(0.3f)
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.55f)))),
    )
}

private val OverlayButtonColors
    @Composable get() = IconButtonDefaults.filledTonalIconButtonColors(
        containerColor = Color.Black.copy(alpha = 0.38f),
        contentColor = Color.White,
    )

@Composable
private fun BoxScope.ViewfinderControls(
    target: SendTarget?,
    /** The username of a whisp code in view: Add them, above the shutter. */
    friendCode: String?,
    hearth: Hearth,
    /** A notice in the hearth's place, if one is showing. */
    notice: SnackbarVisuals?,
    zoom: ZoomState?,
    lens: Lens,
    /** Null when the lens can't flash: no flash button. */
    flash: FlashMode?,
    shutter: ShutterState,
    recordingProgress: () -> Float,
    ready: Boolean,
    actions: CameraActions,
    shutterModifier: Modifier,
) {
    val recording = shutter is ShutterState.Recording
    val motion = MaterialTheme.motionScheme
    Row(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // While recording, the timer has the top; the hearth and notices step aside.
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (!recording && actions.onCancel != null) {
                FilledTonalIconButton(
                    onClick = actions.onCancel,
                    enabled = shutter == ShutterState.Idle,
                    colors = OverlayButtonColors,
                    shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.size(48.dp),
                ) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_cancel))
                }
            }
            LeadingPill(
                hearth = if (recording || actions.onCancel != null) Hearth() else hearth,
                notice = notice.takeUnless { recording },
                onOpenHearth = actions.onOpenHearth,
            )
        }
        Spacer(Modifier.width(16.dp))
        if (flash != null) {
        val (flashIcon, flashLabel) = when (flash) {
            FlashMode.Off -> Icons.Rounded.FlashOff to R.string.camera_flash_off
            FlashMode.Auto -> Icons.Rounded.FlashAuto to R.string.camera_flash_auto
            FlashMode.On -> Icons.Rounded.FlashOn to R.string.camera_flash_on
        }
        FilledTonalIconButton(
            onClick = actions.onCycleFlash,
            colors = OverlayButtonColors,
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier
                .size(48.dp)
                .graphicsLayer { alpha = if (recording) 0f else 1f },
        ) {
            AnimatedContent(targetState = flashIcon, label = "flash") { icon ->
                Icon(icon, contentDescription = stringResource(flashLabel))
            }
        }
        }
    }
    if (recording) {
        RecordingIndicator(
            progress = recordingProgress,
            maxMs = MAX_RECORDING_MS,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .safeDrawingPadding()
                .padding(top = 8.dp),
        )
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            // Not the keyboard: the viewfinder has no text field, and a keyboard still
            // closing from another page would lift the shutter to the middle.
            .windowInsetsPadding(WindowInsets.safeDrawing.exclude(WindowInsets.ime))
            .padding(bottom = LocalNavigationBarSpace.current + 16.dp),
    ) {
        // The last code seen stays named while the chip leaves.
        var shownCode by remember { mutableStateOf(friendCode) }
        if (friendCode != null) shownCode = friendCode
        AnimatedVisibility(
            visible = friendCode != null && !recording,
            enter = fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), initialScale = 0.85f),
            exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(targetScale = 0.85f),
        ) {
            shownCode?.let { username -> AddFriendChip(username, onClick = { actions.onAddFriend(username) }) }
        }
        AnimatedVisibility(
            visible = target != null,
            enter = fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), initialScale = 0.85f),
            exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(targetScale = 0.85f),
        ) {
            if (target != null) TargetChip(target, onClear = actions.onClearTarget)
        }
        if (zoom != null && !recording) {
            ZoomControl(zoom, onZoom = actions.onZoom)
        }
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp),
            contentAlignment = Alignment.Center,
        ) {
            ShutterButton(
                state = shutter,
                recordingProgress = recordingProgress,
                enabled = ready,
                canRecord = true,
                addressed = target != null,
                labels = ShutterLabels(
                    photo = stringResource(R.string.camera_capture),
                    capturing = stringResource(R.string.camera_capturing),
                    startRecording = stringResource(R.string.camera_record),
                    stopRecording = stringResource(R.string.camera_stop_recording),
                    recording = stringResource(R.string.camera_recording),
                ),
                onTap = actions.onTap,
                onHoldStart = actions.onHoldStart,
                onHoldEnd = actions.onHoldEnd,
                onHoldDrag = actions.onDragZoom,
                modifier = shutterModifier,
            )
            FilledTonalIconButton(
                onClick = actions.onFlipLens,
                enabled = !recording,
                colors = OverlayButtonColors,
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .size(56.dp)
                    .graphicsLayer { alpha = if (recording) 0f else 1f },
            ) {
                val rotation by animateFloatAsState(
                    targetValue = if (lens == Lens.Front) 180f else 0f,
                    animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
                    label = "flip",
                )
                Icon(
                    Icons.Rounded.Cameraswitch,
                    contentDescription = stringResource(R.string.camera_flip),
                    modifier = Modifier.graphicsLayer { rotationY = rotation },
                )
            }
        }
    }
}

/** "Add @maya": a whisp code in view or in the photo. */
@Composable
private fun AddFriendChip(username: String, onClick: () -> Unit) {
    FilledTonalButton(
        onClick = onClick,
        colors = ButtonDefaults.filledTonalButtonColors(containerColor = Color.Black.copy(alpha = 0.45f), contentColor = Color.White),
        shapes = ButtonDefaults.shapes(),
    ) {
        Icon(Icons.Rounded.PersonAdd, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
        Spacer(Modifier.width(ButtonDefaults.IconSpacing))
        Text(stringResource(R.string.review_add_friend, username), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

internal enum class ReviewLayout(val discardAtTop: Boolean) {
    Inline(false), Above(false), Below(false), TopRight(true), Vertical(true), Rail(true), Split(true), Arc(true), Wheel(true),
}

internal val LocalReviewLayout = staticCompositionLocalOf {
    ReviewLayout.Arc
}

@Composable
private fun DiscardButton(kind: MediaKind, onDiscard: () -> Unit) {
    FilledTonalIconButton(onClick = onDiscard, shapes = IconButtonDefaults.shapes()) {
        val discard = when (kind) {
            MediaKind.PHOTO -> R.string.review_discard
            MediaKind.VIDEO -> R.string.review_discard_video
        }
        Icon(Icons.Rounded.Close, contentDescription = stringResource(discard))
    }
}

@Composable
private fun SaveButton(saved: Boolean, onSave: () -> Unit) {
    IconButton(onClick = onSave, enabled = !saved, shapes = IconButtonDefaults.shapes()) {
        val motion = MaterialTheme.motionScheme
        AnimatedContent(
            targetState = saved,
            transitionSpec = {
                (fadeIn(motion.fastEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), initialScale = 0.4f)) togetherWith
                    fadeOut(motion.fastEffectsSpec())
            },
            label = "save",
        ) { done ->
            if (done) {
                // "Downloaded", not "done": the snackbar says where it went.
                Icon(Icons.Rounded.DownloadDone, contentDescription = stringResource(R.string.review_saved_check))
            } else {
                Icon(Icons.Rounded.Download, contentDescription = stringResource(R.string.review_save))
            }
        }
    }
}

@Composable
private fun ToolPill(content: @Composable () -> Unit) {
    HorizontalFloatingToolbar(
        expanded = true,
        colors = FloatingToolbarDefaults.standardFloatingToolbarColors(),
    ) { content() }
}

@Composable
private fun BoxScope.ReviewControls(
    target: SendTarget?,
    discard: @Composable () -> Unit,
    onText: () -> Unit,
    onDraw: () -> Unit,
    onEmote: (Mark) -> Unit,
    onSave: () -> Unit,
    gallerySave: GallerySave,
    arcExpanded: Boolean,
    onToggleArc: () -> Unit,
    showTools: Boolean,
    send: SendFace,
    friendCode: String?,
    onAddFriend: (String) -> Unit,
    onSend: () -> Unit,
    /** Opens the send sheet to choose (or add) recipients when a target is set. */
    onChoose: () -> Unit,
    onClearTarget: () -> Unit,
    fabModifier: Modifier,
) {
    val layout = LocalReviewLayout.current
    val textAndDraw: @Composable () -> Unit = {
        IconButton(onClick = onText, shapes = IconButtonDefaults.shapes()) {
            Icon(Icons.Rounded.TextFields, stringResource(R.string.caption_add))
        }
        IconButton(onClick = onDraw, shapes = IconButtonDefaults.shapes()) {
            Icon(Icons.Rounded.Draw, stringResource(R.string.markup_open))
        }
    }
    val emoteAndSave: @Composable () -> Unit = {
        EmoteButton(onEmote)
        SaveButton(gallerySave == GallerySave.Saved, onSave)
    }
    val tools: @Composable () -> Unit = {
        textAndDraw()
        emoteAndSave()
    }
    val bottomTools: @Composable () -> Unit = {
        if (showTools) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                discard()
                ToolPill(tools)
            }
        }
    }
    if (showTools && layout.discardAtTop) {
        Row(
            modifier = Modifier.align(Alignment.TopCenter).safeDrawingPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp).fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = if (layout == ReviewLayout.TopRight) Alignment.CenterVertically else Alignment.Top,
        ) {
            discard()
            when (layout) {
                ReviewLayout.TopRight -> ToolPill(tools)
                ReviewLayout.Vertical -> VerticalFloatingToolbar(expanded = true) { tools() }
                else -> Unit
            }
        }
    }
    val arc = layout == ReviewLayout.Arc
    BoxWithConstraints(
        (if (arc) Modifier.matchParentSize() else Modifier.align(Alignment.BottomCenter))
            // The shell consumes the navigation bar even when review covers the tabs.
            .padding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom).asPaddingValues())
            .padding(horizontal = 8.dp)
            .padding(top = if (arc) 8.dp else 16.dp, bottom = if (arc) 0.dp else 16.dp),
    ) {
        if (arc && target != null && maxWidth < 588.dp) {
            ReviewRecipient(
                target, showTools, onChoose, onClearTarget,
                Modifier.align(Alignment.TopEnd).padding(end = 8.dp)
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                    .widthIn(max = minOf(264.dp, maxWidth - 80.dp).coerceAtLeast(0.dp)),
                compact = true,
            )
        }
        // Keep the recipient's full name on Send. Small windows also need a second row.
        val inline = layout == ReviewLayout.Inline && target == null && maxWidth >= 352.dp
        val split = layout == ReviewLayout.Split && showTools
        val radial = arc || (layout == ReviewLayout.Wheel && showTools)
        val centerSend = target == null && split && maxWidth >= 304.dp
        Column(
            modifier = when {
                arc -> Modifier.align(Alignment.BottomCenter).padding(bottom = if (maxWidth >= 588.dp) 16.dp else 0.dp)
                layout == ReviewLayout.Rail || split -> Modifier.fillMaxWidth()
                else -> Modifier
            },
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (showTools && layout == ReviewLayout.Rail) {
                VerticalFloatingToolbar(
                    expanded = true,
                    modifier = Modifier.align(Alignment.End).padding(end = 8.dp),
                ) { tools() }
            }
            if (friendCode != null && send == SendFace.Label) {
                AddFriendChip(friendCode, onClick = { onAddFriend(friendCode) })
            }
            if (target != null && !arc && send == SendFace.Label) {
                val chooseHint = stringResource(R.string.review_choose_recipients)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TargetChip(target, onClear = onClearTarget, modifier = Modifier.weight(1f, fill = false), enabled = showTools)
                    FilledTonalButton(
                        onClick = onChoose,
                        enabled = showTools,
                        colors = ButtonDefaults.filledTonalButtonColors(
                            containerColor = Color.Black.copy(alpha = 0.45f), contentColor = Color.White,
                        ),
                        shapes = ButtonDefaults.shapes(),
                        modifier = Modifier.semantics { if (showTools) onClick(label = chooseHint) { onChoose(); true } },
                    ) { Text(stringResource(R.string.review_choose)) }
                }
            }
            if (radial) {
                RadialReviewTools(
                    arc, arcExpanded, onToggleArc, showTools, gallerySave, onText, onDraw, onEmote, onSave,
                    target, onChoose, onClearTarget,
                ) {
                    SendFab(target, send, onSend, fabModifier, compact = true, autoCollapse = false, arc = arc)
                }
            }
            if (split) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    ToolPill(textAndDraw)
                    if (centerSend) SendFab(target, send, onSend, fabModifier, compact = true)
                    ToolPill(emoteAndSave)
                }
            }
            if (inline) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    bottomTools()
                    SendFab(target, send, onSend, fabModifier, compact = true)
                }
            } else if (!centerSend && !radial) {
                if (!layout.discardAtTop && layout != ReviewLayout.Below) bottomTools()
                SendFab(target, send, onSend, fabModifier, compact = false)
                if (layout == ReviewLayout.Below) bottomTools()
            }
        }
    }
}

/**
 * The send button: ember CTA with a white plane. Addressed, it reads "Send to maya"
 * for as long as review lasts (the only sign of who gets it) and sends on tap,
 * becoming a LoadingIndicator, then a check on a SoftBurst. Unaddressed, "Send to"
 * folds into the icon after 2 s and opens the sheet. White on emberCta is large
 * bold text only.
 */
@Composable
private fun SendFab(
    target: SendTarget?,
    send: SendFace,
    onClick: () -> Unit,
    modifier: Modifier,
    compact: Boolean,
    autoCollapse: Boolean = true,
    arc: Boolean = false,
) {
    val label = target?.let { stringResource(R.string.review_send_to_name, it.name) } ?: stringResource(R.string.review_send_to)
    val height = if (arc) 56.dp else 64.dp
    val ambient = WhispTheme.ambientMotion
    var expanded by remember(compact, target) { mutableStateOf(!compact) }
    if (autoCollapse && !compact && ambient && target == null) {
        LaunchedEffect(Unit) {
            delay(2_000)
            expanded = false
        }
    }
    val sendingLabel = stringResource(R.string.send_state_sending)
    val sentLabel = stringResource(R.string.send_state_sent)
    Surface(
        onClick = onClick,
        enabled = send == SendFace.Label,
        shape = if (arc) CircleShape else RoundedCornerShape(20.dp),
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        shadowElevation = 6.dp,
        modifier = modifier
            .heightIn(min = height)
            .widthIn(min = if (arc) 56.dp else 64.dp)
            .semantics {
                contentDescription = label
                when (send) {
                    SendFace.Busy -> stateDescription = sendingLabel
                    SendFace.Sent -> stateDescription = sentLabel
                    SendFace.Label -> Unit
                }
                liveRegion = LiveRegionMode.Polite
            },
    ) {
        val motion = MaterialTheme.motionScheme
        // Only the glyph changes (plane, working, check): the name stays, so the button keeps its size.
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
            modifier = Modifier
                .heightIn(min = height)
                .padding(horizontal = if (arc) 8.dp else 16.dp)
                .animateContentSize(motion.defaultSpatialSpec()),
        ) {
            AnimatedContent(
                targetState = send,
                transitionSpec = {
                    (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), initialScale = 0.4f)) togetherWith
                        fadeOut(motion.fastEffectsSpec()) using SizeTransform(clip = false)
                },
                contentAlignment = Alignment.Center,
                label = "send-fab",
            ) { face ->
                Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) {
                    when (face) {
                        SendFace.Busy -> LoadingIndicator(color = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.requiredSize(40.dp))
                        SendFace.Sent -> SentBurst(Modifier.requiredSize(34.dp))
                        SendFace.Label -> Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null)
                    }
                }
            }
            if (expanded) {
                // A name too long for one line goes on a second, never off the button.
                Text(
                    label,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    lineHeight = 18.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

/** A video capture's first frame for the send sheet, keyed by the capture it was read from. */
data class VideoPosterState(val file: File? = null, val frame: android.graphics.Bitmap? = null)

/**
 * Reads [media]'s first frame when it is a video, from the moment it is under review.
 * Empty for a photo, while reading, and when the frame cannot be read.
 */
@Composable
fun rememberVideoPoster(media: CapturedMedia?): VideoPosterState {
    val video = media?.file?.takeIf { media.kind == MediaKind.VIDEO }
    val sizePx = with(LocalDensity.current) { SendSheetThumbnailSize.roundToPx() }
    val state by produceState(VideoPosterState(), video, sizePx) {
        value = VideoPosterState()
        if (video != null) value = VideoPosterState(video, VideoPoster.firstFrame(video, sizePx))
    }
    return state
}

/** Crop to the same review frame before clipping the edited result to the square send tile. */
@Composable
internal fun ReviewThumbnail(review: CaptureStage.Review, media: @Composable () -> Unit) {
    val aspect = review.captions.viewportAspect?.takeIf { it.isFinite() && it > 0f } ?: return
    val overlay = remember(review.captions, review.markup.marks) {
        ReviewOverlay(review.captions, review.markup.marks)
    }
    Box(
        Modifier.fillMaxSize().clipToBounds(),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .requiredSize(
                    width = SendSheetThumbnailSize * maxOf(1f, aspect),
                    height = SendSheetThumbnailSize / minOf(1f, aspect),
                )
                .drawWithContent {
                    drawContent()
                    overlay.drawOn(drawContext.canvas.nativeCanvas, size.width.toInt(), size.height.toInt())
                },
        ) { media() }
    }
}

/** A small preview of the capture for the send sheet: the photo, or a video's first frame. */
@Composable
fun CaptureThumbnail(media: CapturedMedia, poster: VideoPosterState) {
    when (media.kind) {
        MediaKind.PHOTO -> AsyncImage(
            model = media.file,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        // Until the frame is read (or when it cannot be), the tile stays dark.
        MediaKind.VIDEO -> poster.frame?.takeIf { poster.file == media.file }?.let {
            androidx.compose.foundation.Image(
                bitmap = it.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/** No camera at all, or one that couldn't start (with Try again). */
@Composable
private fun BoxScope.CameraUnavailable(availability: CameraAvailability, onRetry: () -> Unit) {
    when (availability) {
        CameraAvailability.None -> StatusPane(
            icon = Icons.Rounded.NoPhotography,
            title = stringResource(R.string.camera_none_title),
            body = stringResource(R.string.camera_none_body),
            modifier = Modifier.align(Alignment.Center),
        )
        CameraAvailability.Failed -> StatusPane(
            icon = Icons.Rounded.NoPhotography,
            title = stringResource(R.string.camera_failed_title),
            body = stringResource(R.string.camera_unavailable),
            actionLabel = stringResource(R.string.action_try_again),
            onAction = onRetry,
            modifier = Modifier.align(Alignment.Center),
        )
        CameraAvailability.Starting, CameraAvailability.Ready -> Unit
    }
}

@Composable
fun CameraPermissionScreen(
    permanentlyDenied: Boolean,
    onRequest: () -> Unit,
    onOpenSettings: () -> Unit,
    onCancel: (() -> Unit)? = null,
) {
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
            if (onCancel != null) {
                IconButton(onClick = onCancel, modifier = Modifier.align(Alignment.TopStart).padding(8.dp)) {
                    Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.action_cancel))
                }
            }
            StatusPane(
                icon = Icons.Rounded.PhotoCamera,
                title = stringResource(R.string.camera_permission_title),
                body = stringResource(R.string.camera_permission_body),
                actionLabel = stringResource(
                    if (permanentlyDenied) R.string.camera_permission_settings else R.string.camera_permission_grant,
                ),
                onAction = if (permanentlyDenied) onOpenSettings else onRequest,
            )
        }
    }
}

/** Stand-in for the live camera in previews and screenshot tests. */
@Composable
fun FakeViewfinder() {
    Box(
        Modifier
            .fillMaxSize()
            .background(
                Brush.linearGradient(
                    listOf(Color(0xFF2B1A3F), Color(0xFF8A3B2A), Color(0xFFF2A65A)),
                ),
            ),
    )
}

/** Stand-in capture file for previews and screenshot tests; never read. */
internal val PreviewCapture = CapturedMedia(File("/preview.jpg"), MediaKind.PHOTO)

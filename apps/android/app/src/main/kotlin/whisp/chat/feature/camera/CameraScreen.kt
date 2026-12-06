package whisp.chat.feature.camera

import androidx.camera.core.ImageCapture
import android.view.WindowManager
import android.os.Looper
import android.os.Handler
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.camera.viewfinder.compose.MutableCoordinateTransformer
import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.compose.animation.AnimatedContent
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Groups
import androidx.compose.material.icons.rounded.NoPhotography
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.TextFields
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
import whisp.chat.feature.send.SendStatus
import whisp.chat.feature.send.SendTarget
import whisp.chat.feature.send.TermsDialog
import whisp.chat.feature.viewer.ViewerItem
import whisp.chat.media.WhispPlayer
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.LightSystemBarIcons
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
    val onClearTarget: () -> Unit = {},
    val onDiscard: () -> Unit = {},
    val onSave: () -> Unit = {},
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
)

/** How long the front flash shows before the exposure. */
private const val SCREEN_FLASH_SETTLE_MS = 150L

/** Longest hold-to-record take. */
private const val MAX_RECORDING_MS = 60_000L

/** Expo stops early holds after half a second so a quick press still yields a clip. */
private const val MIN_RECORDING_MS = 500L

@Composable
fun CameraRoute(
    viewModel: CameraViewModel,
    account: Account,
    /** Background send results, shown here while the camera is on screen. */
    sendNotices: Flow<SendNotice>,
    /** Only group whisps are waiting: the hearth pill goes to Friends. */
    onOpenFriends: () -> Unit,
    /** Opens the viewer on unread direct whisps, oldest first (the hearth pill). */
    onOpenWhisps: (List<ViewerItem>) -> Unit = {},
    /** The empty send sheet's Add friends. */
    onAddFriends: () -> Unit = {},
    /** The camera last used, and where to remember a switch. */
    initialLens: Lens = Lens.Back,
    onLensChange: (Lens) -> Unit = {},
    /** Whether a capture is under review (the Expo app's Media screen), for screen analytics. */
    onReviewingChange: (Boolean) -> Unit = {},
    /** Recording or reviewing: the navigation bar steps aside. */
    onImmersiveChange: (Boolean) -> Unit = {},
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
    val unread by viewModel.unreadCount.collectAsStateWithLifecycle()
    val target by viewModel.target.collectAsStateWithLifecycle()
    val controller = remember { CameraController(context.applicationContext) }
    val availability by controller.availability.collectAsStateWithLifecycle()
    val surfaceRequest by controller.surfaceRequest.collectAsStateWithLifecycle()
    var lens by rememberSaveable { mutableStateOf(initialLens) }
    var flash by rememberSaveable { mutableStateOf(FlashMode.Off) }
    var shutter by remember { mutableStateOf<ShutterState>(ShutterState.Idle) }
    val immersive = reviewing || shutter is ShutterState.Recording
    LaunchedEffect(immersive) { onImmersiveChange(immersive) }
    DisposableEffect(Unit) { onDispose { onImmersiveChange(false) } }
    var recordingJob by remember { mutableStateOf<Job?>(null) }
    var recordingStartedAt by remember { mutableStateOf(0L) }
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    if (granted) {
        LaunchedEffect(lens, lifecycleOwner) { controller.bind(lifecycleOwner, lens) }
    }
    LaunchedEffect(flash) { controller.setFlash(flash) }
    val messages = cameraMessageText()
    LaunchedEffect(viewModel) {
        viewModel.messages.collect { snackbar.showSnackbar(messages(it)) }
    }
    val resources = LocalResources.current
    LaunchedEffect(sendNotices) {
        sendNotices.collect { snackbar.showSnackbar(it.message(resources)) }
    }
    BackHandler(enabled = stage is CaptureStage.Review) {
        val review = stage as? CaptureStage.Review
        if (review?.captions?.editingId != null) viewModel.finishCaption() else viewModel.discard()
    }

    if (!granted) {
        CameraPermissionScreen(
            permanentlyDenied = permanentlyDenied,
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
                if (controller.capture(file)) viewModel.onCaptured(file, MediaKind.PHOTO) else viewModel.onCaptureFailed(file)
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
    if (stage is CaptureStage.Viewfinder && availability == CameraAvailability.Ready) {
        LaunchedEffect(Unit) { VolumeShutter.listen { currentTakePhoto() } }
    }

    LightSystemBarIcons()
    Box(Modifier.fillMaxSize()) {
    CameraScreen(
        stage = stage,
        account = account,
        target = target,
        unreadCount = unread,
        lens = lens,
        flash = flash,
        availability = availability,
        shutter = shutter,
        snackbarHostState = snackbar,
        actions = CameraActions(
            onTap = takePhoto,
            onHoldStart = {
                if (shutter == ShutterState.Idle) {
                    shutter = ShutterState.Recording(0f)
                    recordingStartedAt = System.currentTimeMillis()
                    val file = viewModel.newCaptureFile(MediaKind.VIDEO)
                    val ticker = scope.launch {
                        while (isActive) {
                            val elapsed = System.currentTimeMillis() - recordingStartedAt
                            shutter = ShutterState.Recording((elapsed.toFloat() / MAX_RECORDING_MS).coerceAtMost(1f))
                            delay(32)
                        }
                    }
                    recordingJob = scope.launch {
                        val result = controller.record(file, MAX_RECORDING_MS)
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
                    scope.launch {
                        val elapsed = System.currentTimeMillis() - recordingStartedAt
                        if (elapsed < MIN_RECORDING_MS) delay(MIN_RECORDING_MS - elapsed)
                        controller.stopRecording()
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
            onClearTarget = viewModel::forgetTarget,
            onDiscard = viewModel::discard,
            onSave = viewModel::save,
            captions = CaptionActions(
                onAdd = viewModel::addCaption,
                onEdit = viewModel::editCaption,
                onText = viewModel::setCaptionText,
                onMove = viewModel::moveCaption,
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
        ),
        viewfinder = {
            surfaceRequest?.let { request ->
                val transformer = remember { MutableCoordinateTransformer() }
                CameraXViewfinder(
                    surfaceRequest = request,
                    coordinateTransformer = transformer,
                    modifier = Modifier
                        .fillMaxSize()
                        // Expo: tap to focus, double-tap to switch cameras, pinch to zoom.
                        .pointerInput(controller) {
                            detectTapGestures(
                                onTap = { offset ->
                                    val point = with(transformer) { offset.transform() }
                                    controller.focus(point.x, point.y)
                                },
                                onDoubleTap = {
                                    if (recordingJob == null) {
                                        lens = if (lens == Lens.Back) Lens.Front else Lens.Back
                                        onLensChange(lens)
                                    }
                                },
                            )
                        }
                        .pointerInput(controller) {
                            detectTransformGestures { _, _, zoom, _ -> if (zoom != 1f) controller.zoomBy(zoom) }
                        },
                )
            }
        },
    )
        if (screenFlashOn) Box(Modifier.fillMaxSize().background(Color.White))
    }
}

@Composable
private fun cameraMessageText(): (CameraMessage) -> String {
    val resources = LocalResources.current
    return { message ->
        when (message) {
            is CameraMessage.Queued ->
                resources.getQuantityString(R.plurals.send_queued, message.recipients, message.recipients)
            is CameraMessage.QueuedToGroup -> resources.getString(R.string.send_queued_group, message.name)
            CameraMessage.CaptureFailed -> resources.getString(R.string.camera_capture_failed)
            CameraMessage.CaptionFailed -> resources.getString(R.string.caption_failed)
            CameraMessage.Saved -> resources.getString(R.string.review_saved)
            CameraMessage.SaveFailed -> resources.getString(R.string.review_save_failed)
        }
    }
}

@Composable
fun CameraScreen(
    stage: CaptureStage,
    account: Account,
    target: SendTarget?,
    unreadCount: Int,
    lens: Lens,
    flash: FlashMode,
    availability: CameraAvailability,
    shutter: ShutterState,
    snackbarHostState: SnackbarHostState,
    actions: CameraActions,
    viewfinder: @Composable () -> Unit,
    reviewMedia: @Composable (CapturedMedia) -> Unit = { media -> ReviewMedia(media) },
) {
    var sheetOpen by rememberSaveable { mutableStateOf(false) }
    val motion = MaterialTheme.motionScheme
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black),
    ) {
        AnimatedContent(
            targetState = stage is CaptureStage.Review,
            transitionSpec = { fadeIn(motion.fastEffectsSpec()) togetherWith fadeOut() },
            label = "camera-stage",
        ) { reviewing ->
            BoxWithConstraints(Modifier.fillMaxSize()) {
                if (reviewing && stage is CaptureStage.Review) {
                    reviewMedia(stage.media)
                    ScrimEdges()
                    val aspect = maxWidth / maxHeight
                    LaunchedEffect(aspect) { actions.onCaptionViewport(aspect) }
                    CaptionOverlay(
                        captions = stage.captions,
                        actions = actions.captions,
                        modifier = Modifier.imePadding(),
                    )
                    val editingCaption = stage.captions.editingId != null
                    ReviewControls(
                        kind = stage.media.kind,
                        target = target,
                        hasCaption = !stage.captions.isEmpty,
                        editingCaption = editingCaption,
                        onDiscard = actions.onDiscard,
                        onSave = actions.onSave,
                        onCaption = { if (editingCaption) actions.captions.onDone() else actions.captions.onAdd(null) },
                        onSendTo = {
                            actions.captions.onDone()
                            sheetOpen = true
                        },
                    )
                } else {
                    viewfinder()
                    if (availability == CameraAvailability.Failed) CameraUnavailable()
                    ScrimEdges()
                    ViewfinderControls(
                        account = account,
                        target = target,
                        unreadCount = unreadCount,
                        lens = lens,
                        flash = flash,
                        shutter = shutter,
                        ready = availability == CameraAvailability.Ready,
                        actions = actions,
                    )
                }
            }
        }
        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .safeDrawingPadding()
                .padding(bottom = 132.dp),
        )
    }

    val review = stage as? CaptureStage.Review
    if (review != null && sheetOpen) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { if (!review.picker.busy) sheetOpen = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(Modifier.fillMaxHeight(0.92f)) {
                SendSheetContent(
                    picker = review.picker,
                    onQueryChange = actions.onQueryChange,
                    onToggle = actions.onToggleFriend,
                    onToggleGroup = actions.onToggleGroup,
                    onRetryFriends = actions.onRetryFriends,
                    onSend = actions.onSend,
                )
            }
        }
        val terms = review.picker.send as? SendStatus.TermsRequired
        if (terms != null) {
            TermsDialog(terms = terms, onAccept = actions.onAcceptTerms, onDismiss = actions.onDismissTerms)
        }
    }
    if (review == null && sheetOpen) sheetOpen = false
}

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
    account: Account,
    target: SendTarget?,
    unreadCount: Int,
    lens: Lens,
    flash: FlashMode,
    shutter: ShutterState,
    ready: Boolean,
    actions: CameraActions,
) {
    val recording = shutter is ShutterState.Recording
    Row(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.size(48.dp))
        AnimatedVisibility(visible = target != null, enter = fadeIn() + scaleIn(), exit = fadeOut() + scaleOut()) {
            if (target != null) TargetChip(target, onClear = actions.onClearTarget)
        }
        val (flashIcon, flashLabel) = when (flash) {
            FlashMode.Off -> Icons.Rounded.FlashOff to R.string.camera_flash_off
            FlashMode.Auto -> Icons.Rounded.FlashAuto to R.string.camera_flash_auto
            FlashMode.On -> Icons.Rounded.FlashOn to R.string.camera_flash_on
        }
        FilledTonalIconButton(
            onClick = actions.onCycleFlash,
            colors = OverlayButtonColors,
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(48.dp),
        ) {
            AnimatedContent(targetState = flashIcon, label = "flash") { icon ->
                Icon(icon, contentDescription = stringResource(flashLabel))
            }
        }
    }
    if (recording) {
        RecordingPill(
            progress = (shutter as ShutterState.Recording).progress,
            modifier = Modifier
                .align(Alignment.TopCenter)
                .safeDrawingPadding()
                .padding(top = 72.dp),
        )
    }
    Row(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .safeDrawingPadding()
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val friendsLabel = if (unreadCount > 0) {
            pluralStringResource(R.plurals.camera_friends_unread, unreadCount, unreadCount)
        } else {
            stringResource(R.string.camera_friends)
        }
        BadgedBox(
            badge = {
                if (unreadCount > 0) {
                    Badge(containerColor = MaterialTheme.colorScheme.primary) {
                        Text(if (unreadCount > 99) "99+" else unreadCount.toString())
                    }
                }
            },
            modifier = Modifier.graphicsLayer { alpha = if (recording) 0f else 1f },
        ) {
            FilledTonalIconButton(
                onClick = actions.onOpenFriends,
                enabled = !recording,
                colors = OverlayButtonColors,
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier
                    .size(56.dp)
                    .semantics { contentDescription = friendsLabel },
            ) {
                Icon(Icons.Rounded.Groups, contentDescription = null)
            }
        }
        ShutterButton(
            state = shutter,
            enabled = ready,
            canRecord = true,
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
        )
        FilledTonalIconButton(
            onClick = actions.onFlipLens,
            enabled = !recording,
            colors = OverlayButtonColors,
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier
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

@Composable
private fun RecordingPill(progress: Float, modifier: Modifier = Modifier) {
    val seconds = (progress * MAX_RECORDING_MS / 1000).toInt()
    Surface(
        color = MaterialTheme.colorScheme.primary,
        contentColor = MaterialTheme.colorScheme.onPrimary,
        shape = CircleShape,
        modifier = modifier,
    ) {
        Text(
            "0:%02d".format(seconds),
            style = MaterialTheme.typography.labelLargeEmphasized,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
        )
    }
}

@Composable
private fun TargetChip(target: SendTarget, onClear: () -> Unit) {
    AssistChip(
        onClick = onClear,
        label = { Text(stringResource(R.string.camera_sending_to, target.name)) },
        trailingIcon = {
            Icon(
                Icons.Rounded.Close,
                contentDescription = stringResource(R.string.camera_clear_target),
                modifier = Modifier.size(AssistChipDefaults.IconSize),
            )
        },
        colors = AssistChipDefaults.assistChipColors(
            containerColor = Color.Black.copy(alpha = 0.45f),
            labelColor = Color.White,
            trailingIconContentColor = Color.White,
        ),
        border = null,
        shape = CircleShape,
    )
}

@Composable
private fun BoxScope.ReviewControls(
    kind: MediaKind,
    target: SendTarget?,
    hasCaption: Boolean,
    editingCaption: Boolean,
    onDiscard: () -> Unit,
    onSave: () -> Unit,
    onCaption: () -> Unit,
    onSendTo: () -> Unit,
) {
    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(
        visibleState = shown,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .safeDrawingPadding()
            .imePadding()
            .padding(bottom = 24.dp),
    ) {
        HorizontalFloatingToolbar(
            expanded = true,
            colors = FloatingToolbarDefaults.vibrantFloatingToolbarColors(),
            floatingActionButton = {
                FloatingToolbarDefaults.VibrantFloatingActionButton(onClick = onSendTo) {
                    Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = stringResource(R.string.review_send_to))
                }
            },
        ) {
            IconButton(onClick = onDiscard) {
                val discard = when (kind) {
                    MediaKind.PHOTO -> R.string.review_discard
                    MediaKind.VIDEO -> R.string.review_discard_video
                }
                Icon(Icons.Rounded.Close, contentDescription = stringResource(discard))
            }
            IconButton(onClick = onSave) {
                Icon(Icons.Rounded.Download, contentDescription = stringResource(R.string.review_save))
            }
            IconButton(
                onClick = onCaption,
                colors = if (editingCaption || hasCaption) {
                    IconButtonDefaults.filledIconButtonColors()
                } else {
                    IconButtonDefaults.iconButtonColors()
                },
                shapes = IconButtonDefaults.shapes(),
            ) {
                Icon(
                    Icons.Rounded.TextFields,
                    contentDescription = stringResource(if (editingCaption) R.string.caption_done else R.string.caption_add),
                )
            }
            TextButton(onClick = onSendTo) {
                Text(
                    target?.let { stringResource(R.string.review_send_to_name, it.name) } ?: stringResource(R.string.review_send_to),
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun BoxScope.CameraUnavailable() {
    StatusPane(
        icon = Icons.Rounded.NoPhotography,
        title = stringResource(R.string.camera_unavailable),
        modifier = Modifier.align(Alignment.Center),
    )
}

@Composable
fun CameraPermissionScreen(permanentlyDenied: Boolean, onRequest: () -> Unit, onOpenSettings: () -> Unit) {
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.Center) {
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

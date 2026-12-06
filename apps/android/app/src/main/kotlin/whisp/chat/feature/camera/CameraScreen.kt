package whisp.chat.feature.camera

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
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.FlashAuto
import androidx.compose.material.icons.rounded.FlashOff
import androidx.compose.material.icons.rounded.FlashOn
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.NoPhotography
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Cameraswitch
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.FloatingToolbarDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import whisp.chat.R
import whisp.chat.core.Account
import whisp.chat.data.message
import whisp.chat.feature.send.FriendsState
import whisp.chat.feature.send.RecipientPicker
import whisp.chat.feature.send.SendSheetContent
import whisp.chat.feature.send.PreviewFriends
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.LightSystemBarIcons
import whisp.chat.ui.components.StatusPane
import whisp.chat.ui.theme.WhispTheme
import java.io.File

/** Everything the camera screen can ask for. Defaults make previews terse. */
data class CameraActions(
    val onCapture: () -> Unit = {},
    val onFlipLens: () -> Unit = {},
    val onCycleFlash: () -> Unit = {},
    val onOpenInbox: () -> Unit = {},
    val onSignOut: () -> Unit = {},
    val onDiscard: () -> Unit = {},
    val onQueryChange: (String) -> Unit = {},
    val onToggleFriend: (String) -> Unit = {},
    val onRetryFriends: () -> Unit = {},
    val onSend: () -> Unit = {},
)

@Composable
fun CameraRoute(viewModel: CameraViewModel, account: Account, onOpenInbox: () -> Unit) {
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
    val unread by viewModel.unreadCount.collectAsStateWithLifecycle()
    val controller = remember { CameraController(context.applicationContext) }
    val availability by controller.availability.collectAsStateWithLifecycle()
    val surfaceRequest by controller.surfaceRequest.collectAsStateWithLifecycle()
    var lens by rememberSaveable { mutableStateOf(Lens.Back) }
    var flash by rememberSaveable { mutableStateOf(FlashMode.Off) }
    var capturing by remember { mutableStateOf(false) }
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
    BackHandler(enabled = stage is CaptureStage.Review) { viewModel.discard() }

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

    LightSystemBarIcons()
    CameraScreen(
        stage = stage,
        account = account,
        unreadCount = unread,
        lens = lens,
        flash = flash,
        availability = availability,
        capturing = capturing,
        snackbarHostState = snackbar,
        actions = CameraActions(
            onCapture = {
                if (!capturing) {
                    capturing = true
                    scope.launch {
                        val file = viewModel.newCaptureFile()
                        if (controller.capture(file)) viewModel.onCaptured(file) else viewModel.onCaptureFailed(file)
                        capturing = false
                    }
                }
            },
            onFlipLens = { lens = if (lens == Lens.Back) Lens.Front else Lens.Back },
            onCycleFlash = { flash = flash.next() },
            onOpenInbox = onOpenInbox,
            onSignOut = viewModel::signOut,
            onDiscard = viewModel::discard,
            onQueryChange = viewModel::setQuery,
            onToggleFriend = viewModel::toggle,
            onRetryFriends = viewModel::loadFriends,
            onSend = viewModel::send,
        ),
        viewfinder = {
            surfaceRequest?.let { request ->
                CameraXViewfinder(surfaceRequest = request, modifier = Modifier.fillMaxSize())
            }
        },
    )
}

@Composable
private fun cameraMessageText(): (CameraMessage) -> String {
    val resources = LocalResources.current
    return { message ->
        when (message) {
            is CameraMessage.Queued ->
                resources.getQuantityString(R.plurals.send_queued, message.recipients, message.recipients)
            CameraMessage.CaptureFailed -> resources.getString(R.string.camera_capture_failed)
            is CameraMessage.SignOutFailed ->
                resources.getString(R.string.camera_sign_out_failed, message.error.message(resources))
        }
    }
}

@Composable
fun CameraScreen(
    stage: CaptureStage,
    account: Account,
    unreadCount: Int,
    lens: Lens,
    flash: FlashMode,
    availability: CameraAvailability,
    capturing: Boolean,
    snackbarHostState: SnackbarHostState,
    actions: CameraActions,
    viewfinder: @Composable () -> Unit,
    reviewImage: @Composable (File) -> Unit = { photo ->
        AsyncImage(
            model = photo,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    },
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
            Box(Modifier.fillMaxSize()) {
                if (reviewing && stage is CaptureStage.Review) {
                    reviewImage(stage.photo)
                    ScrimEdges()
                    ReviewControls(onDiscard = actions.onDiscard, onSendTo = { sheetOpen = true })
                } else {
                    viewfinder()
                    if (availability == CameraAvailability.Failed) CameraUnavailable()
                    ScrimEdges()
                    ViewfinderControls(
                        account = account,
                        unreadCount = unreadCount,
                        lens = lens,
                        flash = flash,
                        capturing = capturing,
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
            onDismissRequest = { sheetOpen = false },
            sheetState = sheetState,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(Modifier.fillMaxHeight(0.92f)) {
                SendSheetContent(
                    picker = review.picker,
                    onQueryChange = actions.onQueryChange,
                    onToggle = actions.onToggleFriend,
                    onRetryFriends = actions.onRetryFriends,
                    onSend = actions.onSend,
                )
            }
        }
    }
    if (review == null && sheetOpen) sheetOpen = false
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
    unreadCount: Int,
    lens: Lens,
    flash: FlashMode,
    capturing: Boolean,
    ready: Boolean,
    actions: CameraActions,
) {
    Row(
        modifier = Modifier
            .align(Alignment.TopCenter)
            .fillMaxWidth()
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AccountButton(account = account, onSignOut = actions.onSignOut)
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
    Row(
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .safeDrawingPadding()
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val inboxLabel = if (unreadCount > 0) {
            pluralStringResource(R.plurals.camera_inbox_unread, unreadCount, unreadCount)
        } else {
            stringResource(R.string.camera_inbox)
        }
        BadgedBox(
            badge = {
                if (unreadCount > 0) {
                    Badge(containerColor = MaterialTheme.colorScheme.primary) {
                        Text(if (unreadCount > 99) "99+" else unreadCount.toString())
                    }
                }
            },
        ) {
            FilledTonalIconButton(
                onClick = actions.onOpenInbox,
                colors = OverlayButtonColors,
                shapes = IconButtonDefaults.shapes(),
                modifier = Modifier
                    .size(56.dp)
                    .semantics { contentDescription = inboxLabel },
            ) {
                Icon(Icons.Rounded.Inbox, contentDescription = null)
            }
        }
        ShutterButton(
            onClick = actions.onCapture,
            capturing = capturing,
            enabled = ready,
            label = stringResource(R.string.camera_capture),
            capturingLabel = stringResource(R.string.camera_capturing),
        )
        FilledTonalIconButton(
            onClick = actions.onFlipLens,
            colors = OverlayButtonColors,
            shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.size(56.dp),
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
private fun AccountButton(account: Account, onSignOut: () -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(
            onClick = { open = true },
            modifier = Modifier.size(48.dp),
        ) {
            Avatar(
                name = account.name,
                id = account.id,
                imageUrl = account.imageUrl,
                size = 40.dp,
                shape = CircleShape,
                modifier = Modifier.semantics { contentDescription = account.name },
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }, shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                Text(account.name, style = MaterialTheme.typography.titleMedium)
                account.discordUsername?.let {
                    Text(
                        "@$it",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 4.dp))
            DropdownMenuItem(
                text = { Text(stringResource(R.string.camera_sign_out)) },
                leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Logout, contentDescription = null) },
                onClick = {
                    open = false
                    onSignOut()
                },
            )
        }
    }
}

@Composable
private fun BoxScope.ReviewControls(onDiscard: () -> Unit, onSendTo: () -> Unit) {
    val shown = remember { MutableTransitionState(false).apply { targetState = true } }
    AnimatedVisibility(
        visibleState = shown,
        enter = slideInVertically { it } + fadeIn(),
        exit = slideOutVertically { it } + fadeOut(),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .safeDrawingPadding()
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
                Icon(Icons.Rounded.Close, contentDescription = stringResource(R.string.review_discard))
            }
            TextButton(onClick = onSendTo) {
                Text(stringResource(R.string.review_send_to), style = MaterialTheme.typography.titleMedium)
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
                    listOf(Color(0xFF3A2F6B), Color(0xFF7D5264), Color(0xFFE9A86B)),
                ),
            ),
    )
}

internal val PreviewAccount = Account("me", "Augie", null, "augie")

@Preview(name = "Camera", device = "spec:width=411dp,height=891dp")
@Composable
private fun CameraPreview() {
    WhispTheme(dynamicColor = false) {
        CameraScreen(
            stage = CaptureStage.Viewfinder,
            account = PreviewAccount,
            unreadCount = 3,
            lens = Lens.Back,
            flash = FlashMode.Auto,
            availability = CameraAvailability.Ready,
            capturing = false,
            snackbarHostState = remember { SnackbarHostState() },
            actions = CameraActions(),
            viewfinder = { FakeViewfinder() },
        )
    }
}

@Preview(name = "Camera, review", device = "spec:width=411dp,height=891dp")
@Composable
private fun CameraReviewPreview() {
    WhispTheme(dynamicColor = false) {
        CameraScreen(
            stage = CaptureStage.Review(File("/preview.jpg"), RecipientPicker(FriendsState.Loaded(PreviewFriends))),
            account = PreviewAccount,
            unreadCount = 0,
            lens = Lens.Back,
            flash = FlashMode.Off,
            availability = CameraAvailability.Ready,
            capturing = false,
            snackbarHostState = remember { SnackbarHostState() },
            actions = CameraActions(),
            viewfinder = { FakeViewfinder() },
            reviewImage = { FakeViewfinder() },
        )
    }
}

@Preview(name = "Camera permission")
@Composable
private fun CameraPermissionPreview() {
    WhispTheme(dynamicColor = false) {
        CameraPermissionScreen(permanentlyDenied = false, onRequest = {}, onOpenSettings = {})
    }
}

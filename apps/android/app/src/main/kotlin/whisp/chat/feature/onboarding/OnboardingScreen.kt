package whisp.chat.feature.onboarding

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Mic
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.abs
import whisp.chat.R
import whisp.chat.data.message
import whisp.chat.feature.send.PRIVACY_URL
import whisp.chat.feature.send.TERMS_URL
import whisp.chat.feature.send.openUrl
import whisp.chat.ui.components.MorphShape
import whisp.chat.ui.theme.WhispTheme

/** Permissions still missing on this device, in the order onboarding asks for them. */
fun missingPermissions(context: Context): List<PermissionStep> = buildList {
    fun missing(permission: String) = ContextCompat.checkSelfPermission(context, permission) != PackageManager.PERMISSION_GRANTED
    if (missing(Manifest.permission.CAMERA)) add(PermissionStep.Camera)
    if (missing(Manifest.permission.RECORD_AUDIO)) add(PermissionStep.Microphone)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && missing(Manifest.permission.POST_NOTIFICATIONS)) {
        add(PermissionStep.Notifications)
    }
}

@Composable
fun OnboardingRoute(viewModel: OnboardingViewModel, onNotificationsGranted: () -> Unit) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        val step = (viewModel.state.value as? OnboardingState.Permission)?.step
        if (granted && step == PermissionStep.Notifications) onNotificationsGranted()
        viewModel.next()
    }
    OnboardingScreen(
        state = state,
        onAllow = { step ->
            when (step) {
                PermissionStep.Camera -> launcher.launch(Manifest.permission.CAMERA)
                PermissionStep.Microphone -> launcher.launch(Manifest.permission.RECORD_AUDIO)
                // Only offered on Android 13+ (see missingPermissions).
                PermissionStep.Notifications -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    viewModel.next()
                }
            }
        },
        onSkip = viewModel::next,
        onAcceptPolicy = viewModel::acceptPolicy,
        onSkipPolicy = viewModel::skipPolicy,
        onOpenUrl = context::openUrl,
        onRetryCheck = viewModel::retryCheck,
    )
}

private data class StepContent(val icon: ImageVector, val title: Int, val body: Int, val shape: RoundedPolygon)

private fun PermissionStep.content() = when (this) {
    PermissionStep.Camera -> StepContent(Icons.Rounded.PhotoCamera, R.string.onboarding_camera_title, R.string.onboarding_camera_body, MaterialShapes.Cookie9Sided)
    PermissionStep.Microphone -> StepContent(Icons.Rounded.Mic, R.string.onboarding_mic_title, R.string.onboarding_mic_body, MaterialShapes.Clover8Leaf)
    PermissionStep.Notifications -> StepContent(Icons.Rounded.Notifications, R.string.onboarding_notifications_title, R.string.onboarding_notifications_body, MaterialShapes.Sunny)
}

private val PolicyContent = StepContent(Icons.Rounded.Gavel, R.string.terms_title, R.string.onboarding_terms_body, MaterialShapes.Cookie12Sided)

@Composable
fun OnboardingScreen(
    state: OnboardingState,
    onAllow: (PermissionStep) -> Unit,
    onSkip: () -> Unit,
    onAcceptPolicy: () -> Unit,
    onSkipPolicy: () -> Unit,
    onOpenUrl: (String) -> Unit,
    onRetryCheck: () -> Unit = {},
) {
    val content = when (state) {
        is OnboardingState.Permission -> state.step.content()
        is OnboardingState.Policy, OnboardingState.CheckingPolicy, OnboardingState.Finished -> PolicyContent
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (state is OnboardingState.Permission && state.count > 1) {
                val description = pluralStringResource(R.plurals.onboarding_step, state.count, state.index + 1, state.count)
                val progress by animateFloatAsState((state.index + 1f) / state.count, MaterialTheme.motionScheme.slowSpatialSpec(), label = "step")
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .padding(top = 12.dp, bottom = 8.dp)
                        .clearAndSetSemantics { contentDescription = description },
                ) {
                    LinearWavyProgressIndicator(
                        progress = { progress },
                        color = MaterialTheme.colorScheme.primary,
                        // Wavy on every step, the last included (the default flattens at 100%).
                        amplitude = { 1f },
                        modifier = Modifier.width(160.dp),
                    )
                    Text(
                        description,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                }
            } else {
                Spacer(Modifier.height(40.dp))
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(20.dp)) {
                    // The ember grows brighter with each step taken (spec 11.2).
                    val warmth = when (state) {
                        is OnboardingState.Permission -> (state.index + 1f) / (state.count + 1f)
                        else -> 1f
                    }
                    StepMark(content, warmth)
                    AnimatedContent(
                        targetState = content,
                        transitionSpec = {
                            (slideInHorizontally { it / 3 } + fadeIn()) togetherWith (slideOutHorizontally { -it / 3 } + fadeOut())
                        },
                        label = "onboarding-text",
                    ) { shown ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                stringResource(shown.title),
                                style = MaterialTheme.typography.headlineLargeEmphasized,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(
                                stringResource(shown.body),
                                style = MaterialTheme.typography.bodyLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                            )
                        }
                    }
                    if (state is OnboardingState.Policy) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { onOpenUrl(TERMS_URL) }) { Text(stringResource(R.string.terms_link)) }
                            TextButton(onClick = { onOpenUrl(PRIVACY_URL) }) { Text(stringResource(R.string.privacy_link)) }
                        }
                        state.problem?.let { problem ->
                            Text(
                                when (problem) {
                                    is PolicyProblem.CheckFailed -> stringResource(R.string.terms_check_failed, problem.error.message())
                                    is PolicyProblem.SaveFailed -> stringResource(R.string.terms_save_failed, problem.error.message())
                                },
                                color = MaterialTheme.colorScheme.error,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                }
            }
            val height = ButtonDefaults.MediumContainerHeight
            when (state) {
                is OnboardingState.Permission -> {
                    // The system dialog is up until the step changes: say so, and don't ask twice.
                    var requesting by remember(state.step) { mutableStateOf(false) }
                    Button(
                        onClick = {
                            requesting = true
                            onAllow(state.step)
                        },
                        enabled = !requesting,
                        shapes = ButtonDefaults.shapesFor(height),
                        modifier = Modifier.fillMaxWidth().height(height),
                    ) {
                        if (requesting) {
                            val label = stringResource(R.string.onboarding_requesting)
                            LoadingIndicator(Modifier.size(32.dp).semantics { contentDescription = label })
                        } else {
                            val title = when (state.step) {
                                PermissionStep.Camera -> R.string.camera_permission_grant
                                PermissionStep.Microphone -> R.string.onboarding_allow_microphone
                                PermissionStep.Notifications -> R.string.notifications_turn_on
                            }
                            Text(stringResource(title), style = ButtonDefaults.textStyleFor(height))
                        }
                    }
                    Box(Modifier.height(56.dp), contentAlignment = Alignment.Center) {
                        if (state.step == PermissionStep.Notifications) {
                            // The quiet way out: neutral, so it never competes with Allow.
                            TextButton(
                                onClick = onSkip,
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant),
                            ) { Text(stringResource(R.string.onboarding_skip)) }
                        }
                    }
                }
                is OnboardingState.Policy -> if (state.problem is PolicyProblem.CheckFailed) {
                    Button(
                        onClick = onRetryCheck,
                        shapes = ButtonDefaults.shapesFor(height),
                        modifier = Modifier.fillMaxWidth().height(height),
                    ) { Text(stringResource(R.string.action_try_again), style = ButtonDefaults.textStyleFor(height)) }
                    Box(Modifier.height(56.dp), contentAlignment = Alignment.Center) {
                        TextButton(onClick = onSkipPolicy) { Text(stringResource(R.string.action_not_now)) }
                    }
                } else {
                    Button(
                        onClick = onAcceptPolicy,
                        enabled = !state.saving,
                        shapes = ButtonDefaults.shapesFor(height),
                        modifier = Modifier.fillMaxWidth().height(height),
                    ) {
                        if (state.saving) {
                            LoadingIndicator(color = MaterialTheme.colorScheme.onPrimary, modifier = Modifier.size(32.dp))
                        } else {
                            Text(stringResource(R.string.terms_agree), style = ButtonDefaults.textStyleFor(height))
                        }
                    }
                    Box(Modifier.height(56.dp), contentAlignment = Alignment.Center) {
                        TextButton(onClick = onSkipPolicy, enabled = !state.saving) { Text(stringResource(R.string.action_not_now)) }
                    }
                }
                OnboardingState.CheckingPolicy, OnboardingState.Finished -> Box(
                    Modifier
                        .height(height + 56.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    contentAlignment = Alignment.Center,
                ) {
                    LoadingIndicator(Modifier.size(48.dp))
                }
            }
        }
    }
}

/**
 * The step's icon on an expressive shape that morphs into the next step's shape
 * and turns slowly; its fill warms from a neutral tone to ember as steps are
 * taken ([warmth] 0..1). No halo: the accent is kept for whisps waiting for you.
 */
@Composable
private fun StepMark(content: StepContent, warmth: Float) {
    val progress = remember { Animatable(1f) }
    var from by remember { mutableStateOf(content.shape) }
    var to by remember { mutableStateOf(content.shape) }
    val motion = MaterialTheme.motionScheme
    LaunchedEffect(content.shape) {
        if (content.shape != to) {
            from = to
            to = content.shape
            progress.snapTo(0f)
            progress.animateTo(1f, motion.slowSpatialSpec())
        }
    }
    val morph = remember(from, to) { Morph(from, to) }
    val heat by animateFloatAsState(warmth, motion.slowEffectsSpec(), label = "warmth")
    val scheme = MaterialTheme.colorScheme
    // Warmed all the way it is the brand mark: primary with an onPrimary glyph.
    val fill = lerp(scheme.secondaryContainer, scheme.primary, heat)
    // Lerping the glyph too would turn both gray midway: take whichever ink stands out on the fill.
    val glyph = listOf(scheme.onSecondaryContainer, scheme.onPrimary).maxBy { abs(it.luminance() - fill.luminance()) }
    val turn = if (WhispTheme.ambientMotion) {
        rememberInfiniteTransition(label = "onboarding-turn").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(24_000, easing = LinearEasing)),
            label = "turn",
        )
    } else {
        null
    }
    Box(Modifier.size(260.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(200.dp)
                .graphicsLayer {
                    rotationZ = turn?.value ?: 0f
                    shape = MorphShape(morph, progress.value)
                    clip = true
                }
                .background(fill),
        )
        AnimatedContent(targetState = content.icon, label = "onboarding-icon") { icon ->
            Icon(icon, contentDescription = null, tint = glyph, modifier = Modifier.size(72.dp))
        }
    }
}

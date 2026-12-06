package whisp.chat.feature.auth

import whisp.chat.migration.MigrationNotice
import whisp.chat.ui.components.MigrationNoticeCard
import android.content.ActivityNotFoundException
import androidx.browser.customtabs.CustomTabsIntent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ContainedLoadingIndicator
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import kotlinx.coroutines.delay
import whisp.chat.ui.components.rememberWhispHaptics
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.graphics.shapes.Morph
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import whisp.chat.R
import whisp.chat.data.UiError
import whisp.chat.data.message
import whisp.chat.ui.components.MorphShape
import whisp.chat.ui.theme.DiscordBlurple
import whisp.chat.ui.theme.WhispTheme

@Composable
fun SignInRoute(
    viewModel: SignInViewModel,
    developerSignIn: DeveloperSignIn?,
    /** What the Expo import has to say while signed out ([MigrationNotice.signedOut]). */
    notices: List<MigrationNotice> = emptyList(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    LaunchedEffect(viewModel) {
        viewModel.authorizeUrls.collect { url ->
            try {
                CustomTabsIntent.Builder()
                    .setShowTitle(true)
                    .setShareState(CustomTabsIntent.SHARE_STATE_OFF)
                    .build()
                    .launchUrl(context, url.toUri())
            } catch (_: ActivityNotFoundException) {
                viewModel.onBrowserUnavailable()
            }
        }
    }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { viewModel.onResumed() }
    SignInScreen(
        state = state,
        onSignIn = viewModel::signIn,
        onCancel = viewModel::cancel,
        notices = notices,
        developerEntry = developerSignIn?.let { dev -> { dev.Entry() } },
    )
}

@Composable
fun SignInScreen(
    state: SignInUiState,
    onSignIn: () -> Unit,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
    animate: Boolean = true,
    notices: List<MigrationNotice> = emptyList(),
    /** Debug builds on a local backend: the developer sign-in button. */
    developerEntry: (@Composable () -> Unit)? = null,
) {
    val haptics = rememberWhispHaptics()
    // Success hands off to the signed-in app; a problem coming back is felt too.
    val problem = (state as? SignInUiState.Idle)?.problem
    LaunchedEffect(problem) { if (problem != null) haptics.reject() }
    LaunchedEffect(state == SignInUiState.Finishing) { if (state == SignInUiState.Finishing) haptics.confirm() }
    Surface(modifier = modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        // Scrolls at large font scales, so notices never overlap the button.
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .heightIn(min = maxHeight)
                .padding(horizontal = 24.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.SpaceBetween,
        ) {
          Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 24.dp, bottom = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                BrandMark(animate = animate)
            }
            Text(
                text = stringResource(R.string.sign_in_wordmark),
                style = MaterialTheme.typography.displayMediumEmphasized.copy(letterSpacing = (-1).sp),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(12.dp))
            Text(
                text = stringResource(R.string.sign_in_tagline),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 16.dp),
            )
            Spacer(Modifier.height(16.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    Icons.Rounded.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.sign_in_promise),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
          }
          Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 32.dp)) {
            for (notice in notices) MigrationNoticeCard(notice, Modifier.padding(bottom = 16.dp))
            ProblemCard(problem = problem)
            SignInAction(state = state, onSignIn = onSignIn, onCancel = onCancel)
            developerEntry?.invoke()
          }
        }
        }
    }
}

@Composable
private fun SignInAction(state: SignInUiState, onSignIn: () -> Unit, onCancel: () -> Unit) {
    val busy = state !is SignInUiState.Idle
    val height = 64.dp
    Button(
        onClick = onSignIn,
        enabled = !busy,
        shapes = ButtonDefaults.shapesFor(height),
        colors = ButtonDefaults.buttonColors(
            containerColor = DiscordBlurple,
            contentColor = Color.White,
            disabledContainerColor = DiscordBlurple.copy(alpha = 0.72f),
            disabledContentColor = Color.White,
        ),
        contentPadding = ButtonDefaults.contentPaddingFor(height),
        modifier = Modifier
            .fillMaxWidth()
            .height(height),
    ) {
        AnimatedContent(
            targetState = state,
            contentKey = { it::class },
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "sign-in-action",
        ) { current ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                when (current) {
                    is SignInUiState.Idle -> {
                        Icon(
                            painterResource(R.drawable.ic_discord),
                            contentDescription = null,
                            modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)),
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            stringResource(R.string.sign_in_discord),
                            style = ButtonDefaults.textStyleFor(height),
                        )
                    }
                    else -> {
                        ContainedLoadingIndicator(
                            containerColor = Color.White.copy(alpha = 0.18f),
                            indicatorColor = Color.White,
                            modifier = Modifier.size(40.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = stringResource(
                                if (current == SignInUiState.Finishing) {
                                    R.string.sign_in_finishing
                                } else {
                                    R.string.sign_in_waiting
                                },
                            ),
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
        }
    }
    Box(Modifier.height(48.dp), contentAlignment = Alignment.Center) {
        AnimatedVisibility(visible = state == SignInUiState.WaitingForBrowser, enter = fadeIn(), exit = fadeOut()) {
            TextButton(onClick = onCancel) { Text(stringResource(R.string.sign_in_cancel)) }
        }
    }
}

@Composable
private fun ProblemCard(problem: SignInProblem?) {
    AnimatedVisibility(visible = problem != null) {
        val text = when (problem) {
            is SignInProblem.Core -> problem.error.message()
            SignInProblem.NoBrowser -> stringResource(R.string.sign_in_no_browser)
            null -> ""
        }
        Card(
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ),
            shape = MaterialTheme.shapes.large,
            modifier = Modifier
                .fillMaxWidth()
                .padding(bottom = 16.dp)
                .semantics { liveRegion = LiveRegionMode.Polite },
        ) {
            Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(16.dp))
        }
    }
}

/**
 * The hero (spec 5.2): the flame on a Cookie12 that morphs to a SoftBurst, a
 * Flower and back every 2.4 s on the slow spatial spring, turning once per 18 s.
 * Static Cookie12 when frozen, so the splash hand-off never jumps.
 */
@Composable
private fun BrandMark(animate: Boolean) {
    val shapes = remember { listOf(MaterialShapes.Cookie12Sided, MaterialShapes.SoftBurst, MaterialShapes.Flower) }
    val morphs = remember { shapes.indices.map { i -> Morph(shapes[i], shapes[(i + 1) % shapes.size]) } }
    val live = animate && WhispTheme.ambientMotion
    var step by remember { mutableIntStateOf(0) }
    val progress = remember { Animatable(0f) }
    val slow = MaterialTheme.motionScheme.slowSpatialSpec<Float>()
    if (live) {
        LaunchedEffect(Unit) {
            while (true) {
                delay(2_400)
                progress.animateTo(1f, slow)
                step = (step + 1) % morphs.size
                progress.snapTo(0f)
            }
        }
    }
    val rotation = if (live) {
        rememberInfiniteTransition(label = "brand").animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(tween(18_000, easing = LinearEasing)),
            label = "rotation",
        )
    } else {
        null
    }
    val ember = WhispTheme.brand.ember
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .size(280.dp)
            .drawBehind {
                drawCircle(
                    Brush.radialGradient(listOf(ember.copy(alpha = 0.28f), Color.Transparent)),
                    radius = size.minDimension / 2,
                )
            },
    ) {
        Box(
            Modifier
                .size(240.dp)
                .graphicsLayer {
                    rotationZ = rotation?.value ?: 0f
                    shape = MorphShape(morphs[step], progress.value)
                    clip = true
                }
                .background(MaterialTheme.colorScheme.primaryContainer),
        )
        Image(
            painter = painterResource(R.drawable.whisp_flame),
            contentDescription = null,
            colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onPrimaryContainer),
            modifier = Modifier.height(132.dp),
        )
    }
}

@Preview(name = "Sign in")
@Composable
private fun SignInPreview() {
    WhispTheme(dynamicColor = false) {
        SignInScreen(SignInUiState.Idle(), onSignIn = {}, onCancel = {}, animate = false)
    }
}

@Preview(name = "Sign in, waiting (dark)", uiMode = android.content.res.Configuration.UI_MODE_NIGHT_YES)
@Composable
private fun SignInWaitingPreview() {
    WhispTheme(dynamicColor = false) {
        SignInScreen(SignInUiState.WaitingForBrowser, onSignIn = {}, onCancel = {}, animate = false)
    }
}

@Preview(name = "Sign in, error")
@Composable
private fun SignInErrorPreview() {
    WhispTheme(dynamicColor = false) {
        SignInScreen(
            SignInUiState.Idle(SignInProblem.Core(UiError.NotAvailableYet)),
            onSignIn = {},
            onCancel = {},
            animate = false,
        )
    }
}

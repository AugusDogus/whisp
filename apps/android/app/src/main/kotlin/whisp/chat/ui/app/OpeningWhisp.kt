package whisp.chat.ui.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import whisp.chat.R
import whisp.chat.core.NotificationTarget
import whisp.chat.data.message
import whisp.chat.feature.viewer.OpeningHero
import whisp.chat.feature.viewer.viewerBackdrop
import whisp.chat.push.NotificationOpens
import whisp.chat.ui.theme.WhispDarkScope

/** A real modal window also intercepts Back, keyboard focus and touches over existing sheets. */
@Composable
internal fun OpeningWhisp(opens: NotificationOpens, state: AppState, onboarded: Boolean) {
    val request = opens.pending ?: return
    if (state is AppState.SignedOut || state is AppState.StartupFailed || !onboarded ||
        (state is AppState.SignedIn && request.accountId != null && request.accountId != state.account.id)
    ) {
        LaunchedEffect(request) { opens.cancel(request) }
        return
    }
    if (!request.isMessage) return
    val target = request.target
    val sender = if (target is NotificationTarget.Whisp && request.error == null && state is AppState.SignedIn) {
        key(request, state.account.id) {
            val preview = remember { opens.senderPreview(state.account.id, target.senderId) }
            val friend by preview.collectAsStateWithLifecycle(null)
            friend
        }
    } else null
    val cancel = { opens.cancel(request) }
    Dialog(
        onDismissRequest = cancel,
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        WhispDarkScope {
            if (target is NotificationTarget.Whisp && request.error == null) {
                Box(Modifier.fillMaxSize().viewerBackdrop()) {
                    // The first snapshot arrives asynchronously. Never flash a bare ring before the face.
                    if (sender != null) {
                        OpeningHero(
                            senderId = sender.id,
                            name = sender.name,
                            imageUrl = sender.imageUrl,
                            description = stringResource(R.string.notification_opening_from, sender.name),
                        )
                    } else {
                        Text(
                            stringResource(R.string.notification_opening),
                            color = MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(24.dp),
                        )
                    }
                    TextButton(onClick = cancel, modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(12.dp)) {
                        Text(stringResource(R.string.action_cancel))
                    }
                }
                return@WhispDarkScope
            }
            Surface(Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically),
                ) {
                    val error = request.error
                    if (error == null) {
                        LoadingIndicator()
                        Text(stringResource(R.string.notification_opening), style = MaterialTheme.typography.titleMedium)
                    } else {
                        Text(stringResource(R.string.viewer_failed), style = MaterialTheme.typography.titleMedium)
                        Text(error.message(), textAlign = TextAlign.Center)
                        if (error.retryable) {
                            Button(onClick = { opens.retry(request) }) { Text(stringResource(R.string.action_try_again)) }
                        }
                    }
                    TextButton(onClick = cancel) { Text(stringResource(R.string.action_cancel)) }
                }
            }
        }
    }
}

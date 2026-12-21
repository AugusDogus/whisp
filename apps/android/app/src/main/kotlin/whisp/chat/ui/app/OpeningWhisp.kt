package whisp.chat.ui.app

import androidx.compose.foundation.layout.Arrangement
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
import whisp.chat.R
import whisp.chat.data.message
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
    val cancel = { opens.cancel(request) }
    Dialog(
        onDismissRequest = cancel,
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        WhispDarkScope {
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

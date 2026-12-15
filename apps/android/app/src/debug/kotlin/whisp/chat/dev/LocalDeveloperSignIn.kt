package whisp.chat.dev

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentPaste
import androidx.compose.material.icons.rounded.DeveloperMode
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError
import whisp.chat.data.message
import whisp.chat.feature.auth.DeveloperSignIn
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI

/** Debug builds offer developer sign-in only against a local backend. */
fun developerSignIn(core: WhispCoreInterface, scope: CoroutineScope, apiBaseUrl: String): DeveloperSignIn? =
    if (isLocalOrigin(apiBaseUrl)) LocalDeveloperSignIn(core, scope) else null

/**
 * Mirrors whisp-core's own check (it refuses dev sessions elsewhere anyway):
 * loopback, the Android emulator host, or a private network address.
 */
internal fun isLocalOrigin(url: String): Boolean {
    val host = runCatching { URI(url).host }.getOrNull()?.removeSurrounding("[", "]") ?: return false
    if (host.equals("localhost", ignoreCase = true)) return true
    // Only literal addresses: never resolve a name here.
    val literal = host.all { it.isDigit() || it == '.' } || host.contains(':')
    if (!literal) return false
    val address = runCatching { InetAddress.getByName(host) }.getOrNull() ?: return false
    return when (address) {
        is Inet4Address -> address.isLoopbackAddress || address.isSiteLocalAddress
        is Inet6Address -> address.isLoopbackAddress || (address.address[0].toInt() and 0xFE) == 0xFC
        else -> false
    }
}

sealed interface DevSignInState {
    data object Idle : DevSignInState

    data object Signing : DevSignInState

    data class Failed(val error: UiError) : DevSignInState
}

/** Calls `signInWithDevSession`; the session listener then switches the app to the signed-in graph. */
class LocalDeveloperSignIn(
    private val core: WhispCoreInterface,
    private val scope: CoroutineScope,
) : DeveloperSignIn {
    private val _state = MutableStateFlow<DevSignInState>(DevSignInState.Idle)
    val state: StateFlow<DevSignInState> = _state.asStateFlow()

    override fun signIn(sessionToken: String) {
        val token = sessionToken.trim()
        if (token.isEmpty() || _state.value == DevSignInState.Signing) return
        _state.value = DevSignInState.Signing
        scope.launch {
            _state.value = when (val outcome = CoreOutcome.action("dev sign in") { core.signInWithDevSession(token) }) {
                is CoreOutcome.Success -> DevSignInState.Idle
                is CoreOutcome.Failure -> DevSignInState.Failed(outcome.error)
            }
        }
    }

    override fun sessionToken(intent: Intent): String? =
        intent.getStringExtra(EXTRA_SESSION_TOKEN)?.trim()?.takeIf { it.isNotEmpty() }

    @Composable
    override fun Entry() {
        var open by rememberSaveable { mutableStateOf(false) }
        val state by state.collectAsState()
        TextButton(onClick = { open = true }) {
            Icon(Icons.Rounded.DeveloperMode, contentDescription = null, modifier = Modifier.padding(end = 8.dp))
            Text("Developer sign-in")
        }
        if (open) {
            TokenDialog(state = state, onSubmit = ::signIn, onDismiss = { open = false })
        }
    }

    @Composable
    private fun TokenDialog(state: DevSignInState, onSubmit: (String) -> Unit, onDismiss: () -> Unit) {
        var token by rememberSaveable { mutableStateOf("") }
        val clipboard = LocalClipboard.current
        var pasteRequested by rememberSaveable { mutableStateOf(false) }
        if (pasteRequested) {
            LaunchedEffect(Unit) {
                clipboard.getClipEntry()?.clipData?.getItemAt(0)?.text?.let { token = it.toString().trim() }
                pasteRequested = false
            }
        }
        AlertDialog(
            onDismissRequest = onDismiss,
            icon = { Icon(Icons.Rounded.DeveloperMode, contentDescription = null) },
            title = { Text("Developer sign-in") },
            text = {
                Column {
                    Text(
                        "Paste a sessionToken printed by `bun tooling/native-dev/cli.ts seed`.",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedTextField(
                        value = token,
                        onValueChange = { token = it },
                        label = { Text("Session token") },
                        singleLine = true,
                        enabled = state != DevSignInState.Signing,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Go),
                        trailingIcon = {
                            IconButton(onClick = { pasteRequested = true }) {
                                Icon(Icons.Rounded.ContentPaste, contentDescription = "Paste")
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 16.dp),
                    )
                    when (state) {
                        DevSignInState.Signing -> LoadingIndicator(Modifier.padding(top = 12.dp))
                        is DevSignInState.Failed -> Text(
                            state.error.message(),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        DevSignInState.Idle -> Unit
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { onSubmit(token) },
                    enabled = token.isNotBlank() && state != DevSignInState.Signing,
                ) { Text("Sign in") }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
    }

    companion object {
        const val EXTRA_SESSION_TOKEN = "whisp.dev.sessionToken"
    }
}

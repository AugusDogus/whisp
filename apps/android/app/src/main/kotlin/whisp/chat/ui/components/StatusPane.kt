package whisp.chat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Logout
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.Construction
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import whisp.chat.R
import whisp.chat.core.FailureReason
import whisp.chat.data.UiError
import whisp.chat.data.message

/** Centered illustration + text for empty and error states, with an optional action. */
@Composable
fun StatusPane(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            modifier = Modifier
                .size(88.dp)
                .clip(MaterialShapes.Cookie7Sided.toShape())
                .background(MaterialTheme.colorScheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.size(36.dp),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .padding(top = 4.dp)
                .semantics { heading() },
        )
        if (body != null) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
        if (actionLabel != null && onAction != null) {
            Button(onClick = onAction, modifier = Modifier.padding(top = 4.dp)) { Text(actionLabel) }
        }
    }
}

/** [StatusPane] for a failed load, offering a retry only when it can help. */
@Composable
fun ErrorPane(
    title: String,
    error: UiError,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    body: String = error.message(),
) {
    StatusPane(
        icon = error.icon(),
        title = title,
        body = body,
        actionLabel = if (error.retryable) stringResource(R.string.action_try_again) else null,
        onAction = onRetry,
        modifier = modifier,
    )
}

fun UiError.icon(): ImageVector = when (this) {
    UiError.NotAvailableYet -> Icons.Rounded.Construction
    UiError.Offline -> Icons.Rounded.CloudOff
    UiError.DeviceLocked -> Icons.Rounded.Lock
    UiError.SignedOut -> Icons.AutoMirrored.Rounded.Logout
    UiError.Gone -> Icons.Rounded.SearchOff
    UiError.FinishingUpdate -> Icons.Rounded.RestartAlt
    is UiError.Failure -> if (reason == FailureReason.OFFLINE) Icons.Rounded.CloudOff else Icons.Rounded.ErrorOutline
    is UiError.Problem -> Icons.Rounded.ErrorOutline
}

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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.foundation.layout.heightIn
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.graphics.shapes.RoundedPolygon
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

/**
 * Centered hero + text for empty and error states, with at most one action
 * (spec 3.8): the hero is an expressive [heroShape] container with a glyph.
 */
@Composable
fun StatusPane(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    body: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    heroShape: RoundedPolygon = MaterialShapes.Cookie9Sided,
    heroSize: Dp = 160.dp,
    // Neutral by default: ember means "unseen and waiting", not "empty".
    heroContainer: Color = MaterialTheme.colorScheme.secondaryContainer,
    heroContent: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    /** Extra content under the action, such as a secondary button. */
    footer: (@Composable () -> Unit)? = null,
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val shape = heroShape.toShape()
        Box(
            modifier = Modifier
                .padding(bottom = 8.dp)
                .size(heroSize)
                .clip(shape)
                .background(heroContainer),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = heroContent,
                modifier = Modifier.size(heroSize * 0.3f),
            )
        }
        Text(
            text = title,
            style = MaterialTheme.typography.headlineSmallEmphasized,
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
            Button(
                onClick = onAction,
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp),
            ) { Text(actionLabel) }
        }
        footer?.invoke()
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
    heroSize: Dp = 120.dp,
    footer: (@Composable () -> Unit)? = null,
) {
    StatusPane(
        icon = error.icon(),
        title = title,
        body = body,
        actionLabel = if (error.retryable) stringResource(R.string.action_try_again) else null,
        onAction = onRetry,
        modifier = modifier,
        heroShape = MaterialShapes.Sunny,
        heroSize = heroSize,
        heroContainer = MaterialTheme.colorScheme.secondaryContainer,
        heroContent = MaterialTheme.colorScheme.onSecondaryContainer,
        footer = footer,
    )
}

fun UiError.icon(): ImageVector = when (this) {
    UiError.NotAvailableYet -> Icons.Rounded.Construction
    UiError.InboxUnavailable, UiError.Offline -> Icons.Rounded.CloudOff
    UiError.DeviceLocked -> Icons.Rounded.Lock
    UiError.SignedOut -> Icons.AutoMirrored.Rounded.Logout
    UiError.Gone -> Icons.Rounded.SearchOff
    UiError.FinishingUpdate -> Icons.Rounded.RestartAlt
    is UiError.Failure -> if (reason == FailureReason.OFFLINE) Icons.Rounded.CloudOff else Icons.Rounded.ErrorOutline
    UiError.IncompleteInvitation, is UiError.Problem -> Icons.Rounded.ErrorOutline
}

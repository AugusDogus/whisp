package whisp.chat.ui.components

import androidx.compose.foundation.shape.CircleShape
import android.icu.text.ListFormatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import whisp.chat.R
import whisp.chat.core.ConversationEncryption

/**
 * A warning that a direct or group conversation lost post-quantum protection
 * (whisp-core's `conversationEncryption`), naming whose older whisp caused it.
 * Every whisp is end-to-end encrypted, so the usual protection goes unsaid:
 * nothing shows unless the conversation was downgraded.
 */
@Composable
fun EncryptionRow(
    encryption: ConversationEncryption,
    /** A user's display name; null for people you don't know (and for you). */
    nameOf: (String) -> String?,
    myId: String,
    modifier: Modifier = Modifier,
) {
    val (icon, title, body) = when (encryption) {
        ConversationEncryption.NotEstablished, ConversationEncryption.PostQuantum, ConversationEncryption.Classical -> return
        is ConversationEncryption.Downgraded -> {
            val you = stringResource(R.string.encryption_you)
            val someone = stringResource(R.string.inbox_unknown_sender)
            val names = encryption.classicalUserIds.distinct().map { id -> if (id == myId) you else nameOf(id) ?: someone }.distinct()
            val list = ListFormatter.getInstance(LocalConfiguration.current.locales[0]).format(names)
            Triple(
                Icons.Rounded.LockOpen,
                stringResource(R.string.encryption_downgraded),
                stringResource(R.string.encryption_downgraded_body, list),
            )
        }
    }
    val scheme = MaterialTheme.colorScheme
    Row(
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        modifier = modifier
            .fillMaxWidth()
            .background(scheme.surfaceContainerLow, MaterialTheme.shapes.extraLarge)
            .padding(16.dp)
            .semantics(mergeDescendants = true) {},
    ) {
        Box(
            Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(scheme.secondaryContainer),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, contentDescription = null, tint = scheme.onSecondaryContainer, modifier = Modifier.size(22.dp)) }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleMediumEmphasized)
            Text(body, style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
        }
    }
}

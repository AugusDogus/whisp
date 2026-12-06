package whisp.chat.ui.components

import android.icu.text.ListFormatter
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.LockOpen
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import whisp.chat.R
import whisp.chat.core.ConversationEncryption

/**
 * How a direct or group conversation is protected (whisp-core's
 * `conversationEncryption`), explaining a post-quantum downgrade by naming whose
 * older whisp caused it. Shows nothing before the conversation exists.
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
        ConversationEncryption.NotEstablished -> return
        ConversationEncryption.PostQuantum -> Triple(
            Icons.Rounded.Shield,
            stringResource(R.string.encryption_post_quantum),
            stringResource(R.string.encryption_post_quantum_body),
        )
        ConversationEncryption.Classical -> Triple(
            Icons.Rounded.Lock,
            stringResource(R.string.encryption_classical),
            stringResource(R.string.encryption_classical_body),
        )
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
    ListItem(
        leadingContent = { Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        headlineContent = { Text(title) },
        supportingContent = { Text(body) },
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        modifier = modifier.semantics(mergeDescendants = true) {},
    )
}

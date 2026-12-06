package whisp.chat.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import whisp.chat.R
import whisp.chat.migration.MigrationNotice

/** One Expo import notice: calm, informational, dismissible where [onDismiss] is set. */
@Composable
fun MigrationNoticeCard(notice: MigrationNotice, modifier: Modifier = Modifier, onDismiss: (() -> Unit)? = null) {
    val (icon, title, body) = when (notice) {
        MigrationNotice.SignInAgain ->
            Triple(Icons.AutoMirrored.Rounded.Login, R.string.migration_sign_in_again_title, R.string.migration_sign_in_again_body)
        is MigrationNotice.OlderWhispsLocked ->
            Triple(Icons.Rounded.History, R.string.migration_older_whisps_title, R.string.migration_older_whisps_body)
        MigrationNotice.RestartToFinish ->
            Triple(Icons.Rounded.RestartAlt, R.string.migration_restart_title, R.string.migration_restart_body)
    }
    Card(
        colors = CardDefaults.cardColors(
            // Informational, not an error: a neutral surface, like the search field.
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        shape = MaterialTheme.shapes.extraLarge,
        modifier = modifier.fillMaxWidth(),
    ) {
        Row(
            Modifier.padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = if (onDismiss == null) 16.dp else 4.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(12.dp))
            Column(
                Modifier
                    .weight(1f)
                    .semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(stringResource(title), style = MaterialTheme.typography.titleSmall)
                Text(
                    stringResource(body),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            onDismiss?.let {
                IconButton(onClick = it, modifier = Modifier.padding(start = 4.dp)) {
                    Icon(
                        Icons.Rounded.Close,
                        contentDescription = stringResource(R.string.action_dismiss),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

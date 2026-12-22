package whisp.chat.feature.friends

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PersonRemove
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import whisp.chat.R
import whisp.chat.core.ConversationEncryption
import whisp.chat.core.Friend
import whisp.chat.core.FriendshipStats
import whisp.chat.core.HistoryFilter
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.EncryptionRow
import java.text.NumberFormat
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun FriendMenu(
    friend: Friend,
    encryption: ConversationEncryption?,
    myId: String,
    onDismiss: () -> Unit,
    onView: (() -> Unit)?,
    onSend: () -> Unit,
    onHistory: () -> Unit,
    onProfile: () -> Unit,
    onRetry: (() -> Unit)?,
    onRemove: () -> Unit,
    onReport: () -> Unit,
    onBlock: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(Modifier.navigationBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row(
                Modifier.fillMaxWidth().clip(MaterialTheme.shapes.large)
                    .clickable(role = Role.Button, onClick = onProfile).padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Avatar(friend.name, friend.id, friend.imageUrl, size = 54.dp, shape = CircleShape)
                Column(Modifier.weight(1f)) {
                    Text(friend.name, style = MaterialTheme.typography.titleLargeEmphasized)
                    Text(stringResource(R.string.friend_view_profile), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
            }
            encryption?.let { EncryptionRow(it, nameOf = { id -> friend.name.takeIf { id == friend.id } }, myId = myId) }
            onView?.let { SheetAction(Icons.Rounded.Visibility, stringResource(R.string.friends_view_whisps), it) }
            FlowRow(
                Modifier.fillMaxWidth().padding(vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilledTonalButton(onClick = onHistory, modifier = Modifier.weight(1f).heightIn(min = 50.dp), contentPadding = ButtonDefaults.TextButtonContentPadding) {
                    Icon(Icons.Rounded.History, contentDescription = null, modifier = Modifier.size(21.dp))
                    Text(stringResource(R.string.friends_history), Modifier.padding(start = 8.dp))
                }
                Button(onClick = onSend, modifier = Modifier.weight(1.15f).heightIn(min = 50.dp), contentPadding = ButtonDefaults.TextButtonContentPadding) {
                    Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(21.dp))
                    Text(stringResource(R.string.friends_send_whisp), Modifier.padding(start = 8.dp))
                }
            }
            onRetry?.let { SheetAction(Icons.Rounded.Refresh, stringResource(R.string.friends_retry_sending), it) }
            FriendshipManagement(onRemove, onReport, onBlock, color = Color.Transparent)
        }
    }
}

@Composable
internal fun FriendshipManagement(
    onRemove: (() -> Unit)?,
    onReport: () -> Unit,
    onBlock: () -> Unit,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.surface,
) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Surface(modifier, shape = MaterialTheme.shapes.large, color = color) {
        Column {
            if (onRemove != null) {
                val state = stringResource(if (expanded) R.string.friend_expanded else R.string.friend_collapsed)
                ListItem(
                    leadingContent = { Icon(Icons.Rounded.Shield, contentDescription = null) },
                    headlineContent = { Text(stringResource(R.string.friend_manage)) },
                    trailingContent = { Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.clickable(role = Role.Button) { expanded = !expanded }.semantics { stateDescription = state },
                )
            }
            AnimatedVisibility(onRemove == null || expanded) {
                Column {
                    if (onRemove != null) HorizontalDivider(Modifier.padding(horizontal = 16.dp))
                    SheetAction(Icons.Rounded.Flag, stringResource(R.string.report_action), onReport)
                    onRemove?.let { SheetAction(Icons.Rounded.PersonRemove, stringResource(R.string.friends_remove), it, destructive = true) }
                    SheetAction(Icons.Rounded.Block, stringResource(R.string.safety_block), onBlock, destructive = true)
                }
            }
        }
    }
}

@Composable
internal fun FriendshipSummary(stats: FriendshipStats, onHistory: (HistoryFilter) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val numbers = NumberFormat.getIntegerInstance(locale)
    val since = DateTimeFormatter.ofPattern("MMMM yyyy", locale).withZone(ZoneId.systemDefault()).format(stats.since)
    Surface(Modifier.padding(top = 14.dp), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(vertical = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                val tile = Modifier.weight(1f).widthIn(min = 90.dp)
                Stat(numbers.format(stats.sent.toLong()), stringResource(R.string.activity_sent), tile) { onHistory(HistoryFilter.SENT) }
                Stat(numbers.format(stats.received.toLong()), stringResource(R.string.activity_received), tile) { onHistory(HistoryFilter.RECEIVED) }
                val days = stats.bestStreak.toInt()
                val best = if (days == 0) stringResource(R.string.friend_no_streak) else pluralStringResource(R.plurals.friend_record_days, days, days)
                Stat(best, stringResource(R.string.friend_best_streak), tile)
            }
            Text(
                stringResource(R.string.friend_since, since), Modifier.padding(top = 8.dp),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Stat(value: String, label: String, modifier: Modifier, onClick: (() -> Unit)? = null) {
    val action = if (onClick == null) Modifier else Modifier.clickable(
        role = Role.Button, onClickLabel = stringResource(R.string.friend_history_action), onClick = onClick,
    )
    Column(
        modifier.clip(MaterialTheme.shapes.medium).then(action).semantics(mergeDescendants = true) {}.padding(vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(value, style = MaterialTheme.typography.titleLargeEmphasized, textAlign = TextAlign.Center)
        Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

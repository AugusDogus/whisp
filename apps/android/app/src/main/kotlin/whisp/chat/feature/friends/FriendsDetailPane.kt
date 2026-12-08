package whisp.chat.feature.friends

import android.content.res.Resources
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.combine
import whisp.chat.R
import whisp.chat.core.InboxItem
import whisp.chat.core.WhispCoreInterface
import whisp.chat.data.friendSnapshots
import whisp.chat.data.groupSnapshots
import whisp.chat.data.inboxSnapshots
import whisp.chat.feature.send.RecipientNames
import whisp.chat.ui.components.AvatarRing
import whisp.chat.ui.components.GroupEmberAvatar
import whisp.chat.ui.components.PersonEmberAvatar
import whisp.chat.ui.components.hearthGlow

/** "maya, theo and riley", or "maya, theo and 3 others": who is waiting, first names (groups by name). */
fun RailItem.waitingName(resources: Resources): String = when (this) {
    is RailItem.FromFriend -> friend.name.substringBefore(' ')
    is RailItem.FromStranger -> name?.substringBefore(' ') ?: resources.getString(R.string.inbox_unknown_sender)
    is RailItem.FromGroup -> group.name
}

fun waitingNames(resources: Resources, rail: List<RailItem>): String {
    val names = rail.map { it.waitingName(resources) }
    if (names.size <= 3) return RecipientNames.list(resources, names)
    return resources.getQuantityString(R.plurals.waiting_names_more, names.size - 2, names[0], names[1], names.size - 2)
}

/**
 * The Friends detail pane before anything is chosen (medium and expanded
 * windows): what is waiting, with View whisps and Open camera, or All caught up.
 * Follows the core directly, since the list's view model lives with its entry.
 */
@Composable
fun FriendsDetailPane(
    core: WhispCoreInterface,
    /** Every waiting direct whisp, oldest first (groups open from their rows). */
    onViewWhisps: (List<InboxItem>, FriendsUiState) -> Unit,
    onOpenCamera: () -> Unit,
) {
    val state by produceState(FriendsUiState(loading = false), core) {
        combine(core.friendSnapshots(), core.groupSnapshots(), core.inboxSnapshots()) { friends, groups, inbox ->
            FriendsUiState(friends = friends, groups = groups, inbox = inbox, loading = false)
        }.collect { value = it }
    }
    FriendsDetailContent(state, onViewWhisps = { onViewWhisps(state.inbox.filter { it.groupId == null }.sortedBy { it.receivedAt }, state) }, onOpenCamera)
}

@Composable
fun FriendsDetailContent(state: FriendsUiState, onViewWhisps: () -> Unit, onOpenCamera: () -> Unit) {
    val rail = state.newRail
    val count = state.totalUnread
    val hasDirect = state.inbox.any { it.groupId == null }
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
            .hearthGlow(count),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(20.dp),
            modifier = Modifier
                .widthIn(max = 440.dp)
                .padding(32.dp),
        ) {
            if (count > 0 && rail.isNotEmpty()) {
                Row(horizontalArrangement = Arrangement.spacedBy((-12).dp)) {
                    rail.take(4).forEach { item ->
                        when (item) {
                            is RailItem.FromFriend -> PersonEmberAvatar(item.friend.name, item.friend.id, item.friend.imageUrl, AvatarRing.Unread(item.count, item.kind), 64.dp)
                            is RailItem.FromStranger -> PersonEmberAvatar(item.name ?: "", item.senderId, null, AvatarRing.Unread(item.count, item.kind), 64.dp)
                            is RailItem.FromGroup -> GroupEmberAvatar(item.group.name, item.group.memberAvatars, AvatarRing.Unread(item.count, null), 64.dp)
                        }
                    }
                }
                Title(pluralStringResource(R.plurals.inbox_new_count, count, count))
                Text(
                    stringResource(R.string.friends_detail_waiting_body, waitingNames(LocalResources.current, rail)),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                )
                if (hasDirect) {
                    Button(onClick = onViewWhisps, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 200.dp)) {
                        Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                        Text(stringResource(R.string.friends_detail_view), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
                    }
                }
                FilledTonalButton(onClick = onOpenCamera, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 200.dp)) {
                    Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Text(stringResource(R.string.friends_detail_camera), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
                }
            } else {
                Box(
                    Modifier
                        .size(96.dp)
                        .clip(MaterialShapes.Cookie9Sided.toShape())
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        painter = painterResource(R.drawable.whisp_flame),
                        contentDescription = null,
                        colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.onSurfaceVariant),
                        modifier = Modifier.height(56.dp),
                    )
                }
                Title(stringResource(R.string.friends_detail_caught_up))
                Button(onClick = onOpenCamera, shapes = ButtonDefaults.shapes(), modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 200.dp)) {
                    Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(ButtonDefaults.IconSize))
                    Text(stringResource(R.string.friends_detail_camera), modifier = Modifier.padding(start = ButtonDefaults.IconSpacing))
                }
            }
        }
    }
}

@Composable
private fun Title(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.headlineMediumEmphasized,
        textAlign = TextAlign.Center,
        modifier = Modifier.semantics { heading() },
    )
}

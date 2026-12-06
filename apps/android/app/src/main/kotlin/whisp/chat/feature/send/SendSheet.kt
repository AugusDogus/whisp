package whisp.chat.feature.send

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.automirrored.rounded.Login
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Gavel
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.graphics.shapes.Morph
import whisp.chat.R
import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.core.GroupSummary
import whisp.chat.data.message
import whisp.chat.feature.friends.FriendOrder
import whisp.chat.feature.friends.streakAtRisk
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.ErrorPane
import whisp.chat.ui.components.GroupAvatar
import whisp.chat.ui.components.MorphShape
import whisp.chat.ui.components.StatusPane
import whisp.chat.ui.components.rememberWhispHaptics
import whisp.chat.ui.components.sectionHeader
import whisp.chat.ui.theme.WhispTheme
import java.time.Instant

/** At most this many faces in the Recent row. */
private const val RECENT_MAX = 8

/**
 * The Recent row (spec 5.6): streaks about to end first, then longer streaks,
 * then whoever you exchanged with last. Only people who can receive whisps.
 */
fun recentFriends(friends: List<Friend>, now: Instant): List<Friend> =
    friends
        .filter { it.encryptionReady && (it.streak > 0u || it.activity != null) }
        .sortedWith(
            compareByDescending<Friend> { it.streakAtRisk(now) }
                .thenByDescending { it.streak }
                .thenByDescending { FriendOrder.lastActivityAt(it) ?: Instant.MIN },
        )
        .take(RECENT_MAX)

/**
 * Content of the "Send to" bottom sheet: the title with the capture, search,
 * picked chips, Recent faces, groups and friends, and the send button.
 */
@Composable
fun ColumnScope.SendSheetContent(
    picker: RecipientPicker,
    onQueryChange: (String) -> Unit,
    onToggle: (String) -> Unit,
    onToggleGroup: (String) -> Unit,
    onRetryFriends: () -> Unit,
    onSend: () -> Unit,
    /** The send went through: the button shows its check burst before the sheet hides. */
    sent: Boolean = false,
    /** The capture being sent, shown beside the title. */
    thumbnail: (@Composable BoxScope.() -> Unit)? = null,
    onAddFriends: () -> Unit = {},
    /** A refusal because the account could not be verified offers signing in again. */
    onSignOut: () -> Unit = {},
    now: Instant = Instant.now(),
) {
    val haptics = rememberWhispHaptics()
    // Once sending starts the selection is settled: taps on faces, rows and chips do nothing.
    val locked = picker.busy || sent
    val toggleFriend = { id: String ->
        if (!locked) {
            haptics.toggle(on = id !in picker.selectedIds)
            onToggle(id)
        }
    }
    val toggleGroup = { id: String ->
        if (!locked) {
            haptics.toggle(on = id != picker.selectedGroupId)
            onToggleGroup(id)
        }
    }
    var explain by rememberSaveable { mutableStateOf<String?>(null) }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = 20.dp),
    ) {
        Text(
            text = stringResource(R.string.send_title),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        if (thumbnail != null) {
            val description = stringResource(R.string.send_capture_preview)
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(MaterialTheme.shapes.large)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                    .semantics { contentDescription = description },
                content = thumbnail,
            )
        }
    }
    Spacer(Modifier.height(16.dp))
    val nobody = (picker.friends as? FriendsState.Loaded)?.let { it.friends.isEmpty() && it.groups.isEmpty() } == true
    // Nothing to search with no friends: the empty state speaks alone.
    if (!nobody) {
        SearchField(
            query = picker.query,
            onQueryChange = onQueryChange,
            enabled = picker.friends is FriendsState.Loaded,
        )
    }
    // The picked faces already show in the list; chips only help while a search hides them.
    val hidden = picker.query.isNotBlank() ||
        picker.selectedFriends.any { it !in picker.visibleFriends } ||
        picker.selectedGroup?.let { it !in picker.visibleGroups } == true
    SelectedChips(
        friends = if (hidden) picker.selectedFriends else emptyList(),
        group = if (hidden) picker.selectedGroup else null,
        onRemove = toggleFriend,
        onRemoveGroup = toggleGroup,
    )
    Box(
        modifier = Modifier
            .weight(1f)
            .fillMaxWidth(),
    ) {
        when (val friends = picker.friends) {
            FriendsState.Loading -> LoadingIndicator(Modifier.align(Alignment.Center).size(64.dp))
            is FriendsState.Failed -> ErrorPane(
                title = stringResource(R.string.send_friends_failed),
                error = friends.error,
                onRetry = onRetryFriends,
                modifier = Modifier.align(Alignment.Center),
            )
            is FriendsState.Loaded -> when {
                friends.friends.isEmpty() && friends.groups.isEmpty() -> StatusPane(
                    icon = Icons.Rounded.Group,
                    title = stringResource(R.string.send_no_friends_title),
                    body = stringResource(R.string.send_no_friends_body),
                    actionLabel = stringResource(R.string.friends_add),
                    onAction = onAddFriends,
                    heroShape = MaterialShapes.Cookie9Sided,
                    heroSize = 140.dp,
                    modifier = Modifier.align(Alignment.Center),
                )
                picker.visibleFriends.isEmpty() && picker.visibleGroups.isEmpty() -> Text(
                    text = stringResource(R.string.send_no_matches, picker.query.trim()),
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(32.dp),
                )
                else -> FriendList(
                    recent = if (picker.query.isBlank()) recentFriends(friends.friends, now) else emptyList(),
                    friends = picker.visibleFriends,
                    groups = picker.visibleGroups,
                    selectedIds = picker.selectedIds,
                    selectedGroupId = picker.selectedGroupId,
                    now = now,
                    onToggle = toggleFriend,
                    onToggleGroup = toggleGroup,
                    onExplain = { explain = it },
                )
            }
        }
        if (!nobody) {
            // The list fades under the send bar instead of being sliced by its edge.
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(24.dp)
                    .background(
                        androidx.compose.ui.graphics.Brush.verticalGradient(
                            listOf(Color.Transparent, MaterialTheme.colorScheme.surfaceContainerLow),
                        ),
                    ),
            )
        }
    }
    if (!nobody) {
        when (val send = picker.send) {
            is SendStatus.Refused -> RefusedBar(send.reason, onSignOut)
            else -> SendBar(picker = picker, sent = sent, onSend = onSend)
        }
    }
    explain?.let { name ->
        AlertDialog(
            onDismissRequest = { explain = null },
            icon = { Icon(Icons.Rounded.Download, contentDescription = null) },
            title = { Text(stringResource(R.string.send_needs_update_title, name)) },
            text = { Text(stringResource(R.string.send_needs_update_body, name)) },
            confirmButton = { TextButton(onClick = { explain = null }) { Text(stringResource(R.string.action_ok)) } },
        )
    }
}

@Composable
private fun SearchField(query: String, onQueryChange: (String) -> Unit, enabled: Boolean) {
    TextField(
        value = query,
        onValueChange = onQueryChange,
        enabled = enabled,
        singleLine = true,
        placeholder = { Text(stringResource(R.string.friends_search)) },
        leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent,
            disabledIndicatorColor = Color.Transparent,
            focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
        ),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
    )
}

@Composable
private fun SelectedChips(
    friends: List<Friend>,
    group: GroupSummary?,
    onRemove: (String) -> Unit,
    onRemoveGroup: (String) -> Unit,
) {
    AnimatedVisibility(
        visible = friends.isNotEmpty() || group != null,
        enter = expandVertically() + fadeIn(),
        exit = shrinkVertically() + fadeOut(),
    ) {
        LazyRow(
            contentPadding = PaddingValues(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(top = 12.dp),
        ) {
            if (group != null) {
                item(key = "group-${group.id}") {
                    InputChip(
                        selected = true,
                        onClick = { onRemoveGroup(group.id) },
                        label = { Text(group.name) },
                        avatar = { GroupAvatar(group.name, group.memberAvatars, size = InputChipDefaults.AvatarSize) },
                        trailingIcon = {
                            Icon(
                                Icons.Rounded.Close,
                                contentDescription = stringResource(R.string.send_remove, group.name),
                                modifier = Modifier.size(InputChipDefaults.IconSize),
                            )
                        },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
            items(friends, key = { it.id }) { friend ->
                InputChip(
                    selected = true,
                    onClick = { onRemove(friend.id) },
                    label = { Text(friend.name) },
                    avatar = {
                        Avatar(name = friend.name, id = friend.id, imageUrl = friend.imageUrl, size = InputChipDefaults.AvatarSize)
                    },
                    trailingIcon = {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = stringResource(R.string.send_remove, friend.name),
                            modifier = Modifier.size(InputChipDefaults.IconSize),
                        )
                    },
                    modifier = Modifier.animateItem(),
                )
            }
        }
    }
}

/**
 * A face that becomes a cookie when picked (Circle to Cookie9, fast spatial
 * spring), with an ember ring and a check that pops in.
 */
@Composable
private fun SelectableFace(
    selected: Boolean,
    size: Dp,
    modifier: Modifier = Modifier,
    group: Boolean = false,
    face: @Composable () -> Unit,
) {
    val motion = MaterialTheme.motionScheme
    val progress by animateFloatAsState(if (selected) 1f else 0f, motion.fastSpatialSpec(), label = "pick")
    val restShape = if (group) MaterialShapes.Clover4Leaf else MaterialShapes.Circle
    val morph = remember(group) { Morph(restShape, MaterialShapes.Cookie9Sided) }
    val ember = WhispTheme.brand.ember
    val outline = MaterialShapes.Cookie9Sided.toShape()
    Box(modifier.size(size + 10.dp), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .size(size + 10.dp)
                .drawBehind {
                    if (progress > 0.01f) {
                        val o = outline.createOutline(this.size, layoutDirection, this)
                        drawOutline(o, ember.copy(alpha = progress.coerceIn(0f, 1f)), style = Stroke(3.dp.toPx()))
                    }
                },
        )
        Box(
            Modifier
                .size(size)
                .graphicsLayer {
                    shape = MorphShape(morph, progress.coerceIn(0f, 1f))
                    clip = true
                },
            contentAlignment = Alignment.Center,
        ) { face() }
        val check by animateFloatAsState(if (selected) 1f else 0f, motion.fastSpatialSpec(), label = "check")
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .size(24.dp)
                .graphicsLayer {
                    scaleX = check.coerceAtLeast(0f)
                    scaleY = check.coerceAtLeast(0f)
                    alpha = check.coerceIn(0f, 1f)
                }
                .background(MaterialTheme.colorScheme.surfaceContainerLow, CircleShape)
                .padding(2.dp)
                .background(ember, CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.Check, contentDescription = null, tint = WhispTheme.brand.onEmber, modifier = Modifier.size(15.dp))
        }
    }
}

@Composable
private fun FriendList(
    recent: List<Friend>,
    friends: List<Friend>,
    groups: List<GroupSummary>,
    selectedIds: List<String>,
    selectedGroupId: String?,
    now: Instant,
    onToggle: (String) -> Unit,
    onToggleGroup: (String) -> Unit,
    onExplain: (String) -> Unit,
) {
    val recentTitle = stringResource(R.string.send_recent)
    val groupsTitle = stringResource(R.string.friends_section_groups)
    val friendsTitle = stringResource(R.string.friends_section_friends)
    val selectedLabel = stringResource(R.string.send_selected)
    LazyColumn(
        contentPadding = PaddingValues(start = ListGutter, end = ListGutter, top = 4.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
        modifier = Modifier.fillMaxSize(),
    ) {
        if (recent.isNotEmpty()) {
            sectionHeader("recent", recentTitle)
            item(key = "recent", contentType = "recent") {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    contentPadding = PaddingValues(horizontal = ListGutter),
                    modifier = Modifier
                        .animateItem()
                        .bleedHorizontally(ListGutter),
                ) {
                    items(recent, key = { "recent-${it.id}" }) { friend ->
                        RecentFace(friend, friend.id in selectedIds, now, selectedLabel) { onToggle(friend.id) }
                    }
                }
            }
        }
        if (groups.isNotEmpty()) {
            sectionHeader("groups", groupsTitle)
            itemsIndexed(groups, key = { _, group -> "group-${group.id}" }) { index, group ->
                val checked = group.id == selectedGroupId
                SegmentedListItem(
                    checked = checked,
                    onCheckedChange = { onToggleGroup(group.id) },
                    shapes = ListItemDefaults.segmentedShapes(index = index, count = groups.size),
                    leadingContent = {
                        SelectableFace(checked, 48.dp, group = true) {
                            GroupAvatar(group.name, group.memberAvatars, size = 48.dp, clipped = false)
                        }
                    },
                    supportingContent = {
                        Text(pluralStringResource(R.plurals.group_members, group.memberCount.toInt(), group.memberCount.toInt()))
                    },
                    modifier = Modifier
                        .animateItem()
                        .semantics { if (checked) stateDescription = selectedLabel },
                ) {
                    Text(group.name, style = if (checked) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleMedium)
                }
            }
        }
        if (friends.isNotEmpty()) {
            sectionHeader("friends", friendsTitle)
            itemsIndexed(friends, key = { _, friend -> friend.id }) { index, friend ->
                val checked = friend.id in selectedIds
                // Friends on app versions without encryption cannot get whisps yet.
                val needsUpdate = !friend.encryptionReady
                SegmentedListItem(
                    checked = checked,
                    onCheckedChange = { if (needsUpdate && !checked) onExplain(friend.name) else onToggle(friend.id) },
                    shapes = ListItemDefaults.segmentedShapes(index = index, count = friends.size),
                    leadingContent = {
                        SelectableFace(checked, 48.dp, modifier = if (needsUpdate) Modifier.graphicsLayer { alpha = 0.5f } else Modifier) {
                            Avatar(name = friend.name, id = friend.id, imageUrl = friend.imageUrl, size = 48.dp)
                        }
                    },
                    supportingContent = when {
                        needsUpdate -> null
                        friend.streak > 0u -> {
                            { Streak(friend.streak, atRisk = friend.streakAtRisk(now)) }
                        }
                        else -> null
                    },
                    trailingContent = if (needsUpdate) {
                        {
                            AssistChip(
                                onClick = { onExplain(friend.name) },
                                label = { Text(stringResource(R.string.send_needs_update)) },
                                leadingIcon = { Icon(Icons.Rounded.Download, contentDescription = null, modifier = Modifier.size(AssistChipDefaults.IconSize)) },
                            )
                        }
                    } else {
                        null
                    },
                    modifier = Modifier
                        .animateItem()
                        .semantics { if (checked) stateDescription = selectedLabel },
                ) {
                    Text(
                        friend.name,
                        style = if (checked) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleMedium,
                        color = if (needsUpdate) MaterialTheme.colorScheme.onSurfaceVariant else Color.Unspecified,
                    )
                }
            }
        }
    }
}

private val ListGutter = 16.dp

/** Lets a horizontally scrolling row reach the screen edges past the list's [gutter]. */
private fun Modifier.bleedHorizontally(gutter: Dp): Modifier = layout { measurable, constraints ->
    val extra = (gutter * 2).roundToPx()
    val placeable = measurable.measure(
        constraints.copy(minWidth = constraints.minWidth + extra, maxWidth = constraints.maxWidth + extra),
    )
    layout(constraints.maxWidth, placeable.height) { placeable.place(-extra / 2, 0) }
}

@Composable
private fun RecentFace(friend: Friend, selected: Boolean, now: Instant, selectedLabel: String, onClick: () -> Unit) {
    val atRisk = friend.streakAtRisk(now)
    val streakDescription = if (friend.streak > 0u) pluralStringResource(R.plurals.send_streak, friend.streak.toInt(), friend.streak.toInt()) else null
    val label = listOfNotNull(friend.name, streakDescription).joinToString(", ")
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .width(80.dp)
            .clip(MaterialTheme.shapes.large)
            .clickable(onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Checkbox
                this.selected = selected
                if (selected) stateDescription = selectedLabel
                onClick { onClick(); true }
            }
            .padding(vertical = 8.dp),
    ) {
        SelectableFace(selected, 56.dp) {
            Avatar(name = friend.name, id = friend.id, imageUrl = friend.imageUrl, size = 56.dp)
        }
        Spacer(Modifier.height(4.dp))
        Text(
            friend.name,
            style = MaterialTheme.typography.labelLargeEmphasized,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
        if (friend.streak > 0u) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Rounded.LocalFireDepartment, contentDescription = null, tint = WhispTheme.brand.ember, modifier = Modifier.size(14.dp))
                Text(
                    friend.streak.toString(),
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (atRisk) {
                    Icon(Icons.Rounded.HourglassBottom, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(12.dp))
                }
            }
        }
    }
}

@Composable
private fun Streak(days: UInt, atRisk: Boolean) {
    val description = pluralStringResource(R.plurals.send_streak, days.toInt(), days.toInt())
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.semantics(mergeDescendants = true) {},
    ) {
        Icon(
            Icons.Rounded.LocalFireDepartment,
            contentDescription = null,
            tint = WhispTheme.brand.ember,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(4.dp))
        Text(description, style = MaterialTheme.typography.bodyMedium)
        if (atRisk) {
            Icon(
                Icons.Rounded.HourglassBottom,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(start = 4.dp).size(14.dp),
            )
        }
    }
}

/** The CTA's three faces: the label, the queueing indicator, the sent check. */
private enum class SendFace { Label, Busy, Sent }

/**
 * The send CTA: full width, 64dp, ember (#D9481F) with a white bold label that
 * names exactly who gets it. Pressed, the label becomes a LoadingIndicator, then
 * a check on a SoftBurst before the sheet hides.
 */
@Composable
private fun SendBar(picker: RecipientPicker, sent: Boolean, onSend: () -> Unit) {
    val count = picker.selectedIds.size
    val group = picker.selectedGroup
    val height = 64.dp
    val brand = WhispTheme.brand
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp)) {
            val failure = (picker.send as? SendStatus.Failed)?.error?.message()
            AnimatedVisibility(visible = failure != null) {
                Text(
                    text = failure.orEmpty(),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier
                        .padding(bottom = 12.dp, start = 8.dp, end = 8.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            val face = when {
                sent -> SendFace.Sent
                picker.busy -> SendFace.Busy
                else -> SendFace.Label
            }
            val label = when {
                group != null -> stringResource(R.string.send_button_group, group.name)
                count == 0 -> stringResource(R.string.send_button_empty)
                count == 1 -> stringResource(R.string.send_button_group, picker.selectedFriends.first().name)
                else -> pluralStringResource(R.plurals.send_button, count, count)
            }
            val sendingLabel = stringResource(R.string.send_state_sending)
            val sentLabel = stringResource(R.string.send_state_sent)
            Button(
                onClick = onSend,
                enabled = picker.hasRecipients && face == SendFace.Label,
                shapes = ButtonDefaults.shapesFor(height),
                colors = ButtonDefaults.buttonColors(
                    containerColor = brand.emberCta,
                    contentColor = Color.White,
                    disabledContainerColor = if (face == SendFace.Label) MaterialTheme.colorScheme.surfaceContainerHighest else brand.emberCta,
                    disabledContentColor = if (face == SendFace.Label) MaterialTheme.colorScheme.onSurfaceVariant else Color.White,
                ),
                contentPadding = ButtonDefaults.contentPaddingFor(height),
                modifier = Modifier
                    .fillMaxWidth()
                    .height(height)
                    .semantics {
                        contentDescription = label
                        when (face) {
                            SendFace.Busy -> stateDescription = sendingLabel
                            SendFace.Sent -> stateDescription = sentLabel
                            SendFace.Label -> Unit
                        }
                        liveRegion = LiveRegionMode.Polite
                    },
            ) {
                val motion = MaterialTheme.motionScheme
                AnimatedContent(
                    targetState = face,
                    transitionSpec = {
                        (slideInVertically(motion.defaultSpatialSpec()) { it / 2 } + fadeIn(motion.defaultEffectsSpec())) togetherWith
                            (slideOutVertically(motion.defaultSpatialSpec()) { -it / 2 } + fadeOut(motion.fastEffectsSpec()))
                    },
                    label = "send-button",
                ) { current ->
                    when (current) {
                        SendFace.Busy -> LoadingIndicator(color = Color.White, modifier = Modifier.size(44.dp))
                        SendFace.Sent -> SentBurst()
                        SendFace.Label -> Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.AutoMirrored.Rounded.Send,
                                contentDescription = null,
                                modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)),
                            )
                            Spacer(Modifier.width(12.dp))
                            // Large bold text: white on emberCta passes at 4.29:1 only this size.
                            Text(label, fontWeight = FontWeight.Bold, fontSize = 18.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/**
 * The server will not take sends from this account: the CTA gives way to a card
 * that says why and offers the one thing that can help, so nothing invites a
 * tap that will fail again.
 */
@Composable
private fun RefusedBar(reason: SendRefusal, onSignOut: () -> Unit) {
    val context = LocalContext.current
    val scheme = MaterialTheme.colorScheme
    val (icon, title, body) = when (reason) {
        SendRefusal.Suspended -> Triple(Icons.Rounded.Block, R.string.send_refused_suspended_title, R.string.send_refused_suspended)
        SendRefusal.Unverified -> Triple(Icons.AutoMirrored.Rounded.Login, R.string.send_refused_unverified_title, R.string.send_refused_unverified)
    }
    val haptics = rememberWhispHaptics()
    LaunchedEffect(reason) { haptics.reject() }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerLow) {
        Column(
            Modifier
                .padding(horizontal = 16.dp, vertical = 12.dp)
                .clip(MaterialTheme.shapes.extraLarge)
                .background(scheme.surfaceContainerHighest)
                .padding(20.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            ) {
                Box(
                    Modifier
                        .size(44.dp)
                        .background(scheme.secondaryContainer, MaterialShapes.Sunny.toShape()),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(icon, contentDescription = null, tint = scheme.onSecondaryContainer, modifier = Modifier.size(22.dp))
                }
                Spacer(Modifier.width(14.dp))
                Column {
                    Text(stringResource(title), style = MaterialTheme.typography.titleMediumEmphasized)
                    Spacer(Modifier.height(2.dp))
                    Text(stringResource(body), style = MaterialTheme.typography.bodyMedium, color = scheme.onSurfaceVariant)
                }
            }
            Spacer(Modifier.height(16.dp))
            FilledTonalButton(
                onClick = {
                    when (reason) {
                        SendRefusal.Suspended -> context.openUrl(TERMS_URL)
                        SendRefusal.Unverified -> onSignOut()
                    }
                },
                shapes = ButtonDefaults.shapes(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp),
            ) {
                Text(
                    stringResource(
                        when (reason) {
                            SendRefusal.Suspended -> R.string.send_learn_more
                            SendRefusal.Unverified -> R.string.send_sign_in_again
                        },
                    ),
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
    }
}

@Composable
private fun SentBurst() {
    val grow = remember { Animatable(0.4f) }
    LaunchedEffect(Unit) { grow.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.5f, stiffness = 600f)) }
    Box(
        Modifier
            .size(44.dp)
            .graphicsLayer {
                scaleX = grow.value
                scaleY = grow.value
                rotationZ = (1f - grow.value) * 90f
            }
            .background(Color.White, MaterialShapes.SoftBurst.toShape()),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.Check, contentDescription = null, tint = WhispTheme.brand.emberCta, modifier = Modifier.size(26.dp))
    }
}

internal val PreviewFriends = listOf(
    Friend("u1", "Avery", null, 12u),
    Friend("u2", "Jordan", null, 3u),
    Friend("u3", "Sam", null, 0u),
    Friend("u4", "Riley", null, 41u),
    Friend("u5", "Morgan", null, 0u),
)

/** Expo "Accept terms to send": shown once, before the first send under a new policy. */
@Composable
fun TermsDialog(terms: SendStatus.TermsRequired, onAccept: () -> Unit, onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = { if (!terms.saving) onDismiss() },
        icon = { Icon(Icons.Rounded.Gavel, contentDescription = null) },
        title = { Text(stringResource(R.string.terms_send_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.terms_send_body))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { context.openUrl(TERMS_URL) }) { Text(stringResource(R.string.terms_link)) }
                    TextButton(onClick = { context.openUrl(PRIVACY_URL) }) { Text(stringResource(R.string.privacy_link)) }
                }
                terms.error?.let { error ->
                    Text(
                        error.message(),
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onAccept, enabled = !terms.saving) {
                Text(stringResource(if (terms.saving) R.string.terms_saving else R.string.terms_accept_send))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, enabled = !terms.saving) { Text(stringResource(R.string.action_not_now)) }
        },
    )
}

const val TERMS_URL = "https://whisp.chat/terms"
const val PRIVACY_URL = "https://whisp.chat/privacy"

fun android.content.Context.openUrl(url: String) {
    try {
        startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, url.toUri()))
    } catch (_: android.content.ActivityNotFoundException) {
        // No browser: nothing sensible to open; the link text stays visible.
    }
}

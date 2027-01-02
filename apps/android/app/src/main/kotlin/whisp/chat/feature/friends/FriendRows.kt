package whisp.chat.feature.friends

import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Error
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PauseCircle
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import whisp.chat.R
import whisp.chat.core.FailureReason
import whisp.chat.core.Friend
import whisp.chat.core.FriendActivity
import whisp.chat.core.GroupSummary
import whisp.chat.core.InboxItem
import whisp.chat.core.MediaKind
import whisp.chat.core.OutboxItem
import whisp.chat.core.OutboxStatus
import whisp.chat.core.PendingSendState
import whisp.chat.core.ReplayableFriend
import whisp.chat.data.FailureCopy
import whisp.chat.ui.app.LocalPageInView
import whisp.chat.ui.app.sharedAvatar
import whisp.chat.ui.components.AvatarRing
import whisp.chat.ui.components.GroupEmberAvatar
import whisp.chat.ui.components.ReceiptGlyph
import whisp.chat.ui.components.PersonEmberAvatar
import whisp.chat.ui.components.StreakBadge
import whisp.chat.ui.components.receiptInk
import whisp.chat.ui.components.relativeToNow
import whisp.chat.ui.theme.WhispTheme
import java.time.Instant

/** Rail entry stagger (spec 7.1): 40 ms apart, at most 6 staggered. */
private const val RAIL_STAGGER_MS = 40L
private const val RAIL_MAX_STAGGERED = 6

// ---------------------------------------------------------------- New rail

/** Faces with unopened whisps, newest first: 64dp turning ember cookies with counts. */
@Composable
fun NewRail(items: List<RailItem>, actions: FriendsActions, modifier: Modifier = Modifier) {
    val list = rememberLazyListState()
    KeepNewestInView(list, items.firstOrNull()?.key)
    LazyRow(
        state = list,
        contentPadding = PaddingValues(horizontal = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        modifier = modifier
            .fillMaxWidth()
            .padding(bottom = 4.dp),
    ) {
        itemsIndexed(items, key = { _, item -> item.key }) { index, item ->
            RailFace(item, index, actions, Modifier.animateItem())
        }
    }
}

@Composable
private fun RailFace(item: RailItem, index: Int, actions: FriendsActions, modifier: Modifier = Modifier) {
    // The user's motion setting, not `pageAmbientMotion`: the pager composes Friends
    // beside the camera before it is seen, and the entry must still play on the
    // first visit. It waits until the page comes into view.
    val ambient = WhispTheme.ambientMotion
    val inView = LocalPageInView.current
    // Stagger in on first appearance (rail entry), not again when Friends comes back
    // (from the viewer, say): the face is already there, so it stays.
    var entered by rememberSaveable { mutableStateOf(!ambient) }
    val entry = remember { Animatable(if (entered) 1f else 0f) }
    LaunchedEffect(inView) {
        if (inView && entry.value < 1f) {
            entered = true
            delay(RAIL_STAGGER_MS * index.coerceAtMost(RAIL_MAX_STAGGERED))
            entry.animateTo(1f, androidx.compose.animation.core.spring(dampingRatio = 0.7f, stiffness = 400f))
        }
    }
    var opening by remember { mutableStateOf(false) }
    val settle by animateFloatAsState(
        targetValue = if (opening) 1f else 0f,
        animationSpec = MaterialTheme.motionScheme.defaultSpatialSpec(),
        label = "rail-settle",
    )
    val name = item.displayName()
    val count = item.count
    val label = pluralStringResource(R.plurals.friends_rail_label, count, name, count)
    val hint = stringResource(R.string.friends_open_whisps)
    val open = {
        opening = true
        item.open(actions)
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = modifier
            .width(84.dp)
            .graphicsLayer {
                alpha = entry.value
                translationY = (1f - entry.value) * 12.dp.toPx()
            }
            .clickable(onClickLabel = hint, role = Role.Button, onClick = open)
            .clearAndSetSemantics {
                contentDescription = label
                role = Role.Button
                onClick(label = hint) { open(); true }
            }
            .padding(vertical = 6.dp),
    ) {
        val faceModifier = Modifier.sharedAvatar(item.key)
        when (item) {
            is RailItem.FromFriend -> PersonEmberAvatar(
                item.friend.name, item.friend.id, item.friend.imageUrl,
                ring = AvatarRing.Unread(item.count), size = 64.dp, showCount = true, settle = settle,
                modifier = faceModifier,
            )
            is RailItem.FromStranger -> PersonEmberAvatar(
                name, item.senderId, null,
                ring = AvatarRing.Unread(item.count), size = 64.dp, showCount = true, settle = settle,
                modifier = faceModifier,
            )
            is RailItem.FromGroup -> GroupEmberAvatar(
                item.group.memberAvatars,
                ring = AvatarRing.Unread(item.count), size = 64.dp, showCount = true, settle = settle,
                modifier = faceModifier,
            )
        }
        Spacer(Modifier.height(4.dp))
        // First names under the faces, as in the Recent row; the spoken label keeps the full name.
        Text(
            text = item.waitingName(LocalResources.current),
            style = MaterialTheme.typography.labelLargeEmphasized,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** The rail as a full-width row, for accessibility text sizes. */
@Composable
fun NewRow(item: RailItem, index: Int, count: Int, actions: FriendsActions, modifier: Modifier = Modifier) {
    val name = item.displayName()
    SegmentedListItem(
        onClick = { item.open(actions) },
        shapes = ListItemDefaults.segmentedShapes(index = index, count = count),
        colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
        leadingContent = {
            when (item) {
                is RailItem.FromGroup -> GroupEmberAvatar(item.group.memberAvatars, AvatarRing.Unread(item.count), 52.dp)
                is RailItem.FromFriend -> PersonEmberAvatar(item.friend.name, item.friend.id, item.friend.imageUrl, AvatarRing.Unread(item.count), 52.dp)
                is RailItem.FromStranger -> PersonEmberAvatar(name, item.senderId, null, AvatarRing.Unread(item.count), 52.dp)
            }
        },
        supportingContent = {
            val kind = when (item) {
                is RailItem.FromFriend -> item.kind
                is RailItem.FromStranger -> item.kind
                is RailItem.FromGroup -> item.group.lastMediaKind
            }
            StatusRow(
                leading = { ReceiptGlyph(kind, sentByMe = false, opened = false) },
                kind = kind,
                text = pluralStringResource(R.plurals.inbox_new_count, item.count, item.count),
                color = receiptInk(kind),
                bold = true,
            )
        },
        modifier = modifier,
    ) {
        Text(name, style = MaterialTheme.typography.titleMediumEmphasized)
    }
}

@Composable
private fun RailItem.displayName(): String = when (this) {
    is RailItem.FromFriend -> friend.name
    is RailItem.FromStranger -> name ?: stringResource(R.string.inbox_unknown_sender)
    is RailItem.FromGroup -> group.name
}

private fun RailItem.open(actions: FriendsActions) = when (this) {
    is RailItem.FromFriend -> actions.onOpenWhisps(friend, key)
    is RailItem.FromStranger -> actions.onOpenStranger(senderId, name, key)
    is RailItem.FromGroup -> actions.onOpenGroup(group)
}

// ---------------------------------------------------------------- Rows

/**
 * A friend: their face, name and streak, and the status line. Tap to
 * open or send, swipe right for History, long-press for more.
 */
@Composable
fun FriendRow(
    friend: Friend,
    unreadKind: MediaKind?,
    index: Int,
    count: Int,
    now: Instant,
    actions: FriendsActions,
    modifier: Modifier = Modifier,
    replayable: ReplayableFriend? = null,
) {
    val unread = friend.unreadCount.toInt()
    val replayLoaded = unread == 0 && replayable?.loaded == true
    val canHoldReplay = unread == 0 && replayable != null && !replayable.loaded
    // Unread rings and numeric badges belong to New. Preserve send progress and errors.
    val ring = when (val state = AvatarRing.of(friend)) {
        is AvatarRing.Unread, AvatarRing.Sent -> AvatarRing.None
        else -> state
    }
    val shapes = ListItemDefaults.segmentedShapes(index = index, count = count)
    val sendLabel = stringResource(R.string.friends_swipe_send)
    val moreLabel = stringResource(R.string.friends_more_actions)
    val holdReplayLabel = stringResource(R.string.activity_hold_to_replay)
    val historyLabel = stringResource(R.string.friends_history)
    val retryLabel = stringResource(R.string.friends_retry_send, friend.name)
    // Unread whisps and loaded replays own the tap. Paused sends remain retryable in Needs attention.
    val open = {
        when {
            unread > 0 -> actions.onOpenWhisps(friend, "row-${friend.id}")
            replayLoaded && replayable != null -> actions.onOpenReplay(friend, replayable, "row-${friend.id}")
            ring == AvatarRing.Paused -> actions.onRetryFriend(friend)
            else -> actions.onSendTo(friend)
        }
    }
    val history = LocalHistoryNavigation.current
    Box(
        modifier = modifier.historySwipe(history, friend).semantics {
            customActions = buildList {
                add(CustomAccessibilityAction(sendLabel) { actions.onSendTo(friend); true })
                if (canHoldReplay && replayable != null) {
                    add(CustomAccessibilityAction(holdReplayLabel) { actions.onHoldReplay(friend, replayable); true })
                }
                if (history != null) add(CustomAccessibilityAction(historyLabel) { history.open(friend); true })
                if (ring == AvatarRing.Paused) add(CustomAccessibilityAction(retryLabel) { actions.onRetryFriend(friend); true })
                add(CustomAccessibilityAction(moreLabel) { actions.onFriendMenu(friend); true })
            }
        },
    ) {
        SegmentedListItem(
            verticalAlignment = Alignment.CenterVertically,
            onClick = open,
            onLongClick = {
                if (canHoldReplay && replayable != null) {
                    actions.onHoldReplay(friend, replayable)
                } else {
                    actions.onFriendMenu(friend)
                }
            },
            onLongClickLabel = if (canHoldReplay) holdReplayLabel else moreLabel,
            shapes = shapes,
            colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
            leadingContent = {
                val accent = MaterialTheme.colorScheme.error
                PersonEmberAvatar(
                    friend.name, friend.id, friend.imageUrl,
                    ring = ring, size = 52.dp,
                    modifier = Modifier
                        .then(if (ring == AvatarRing.Failed) Modifier.failedAccent(accent) else Modifier)
                        .sharedAvatar("row-${friend.id}"),
                )
            },
            supportingContent = {
                val activity = friend.activity
                when {
                    unread > 0 -> {
                        val received = (activity as? FriendActivity.Received)?.takeIf { it.unread }
                        UnreadLine(unread, unreadKind, received?.at?.relativeToNow(now))
                    }
                    replayLoaded && replayable != null -> {
                        UnreadLine(
                            count = replayable.count.toInt(),
                            kind = replayable.mediaKind,
                            time = replayable.openedAt.relativeToNow(now),
                        )
                    }
                    canHoldReplay && replayable != null -> {
                        val received = activity as? FriendActivity.Received
                        HoldToReplayLine(
                            kind = replayable.mediaKind ?: received?.mediaKind,
                            time = (received?.at ?: replayable.openedAt).relativeToNow(now),
                        )
                    }
                    else -> {
                        ActivityLine(activity, now, needsUpdate = ring == AvatarRing.NeedsUpdate)
                    }
                }
            },
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    friend.name,
                    style = if (unread > 0 || replayLoaded) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false),
                )
                if (friend.streak > 0u) StreakBadge(friend.streak, friend.streakHoursLeft(now).takeIf { friend.streakAtRisk(now) })
            }
        }
    }
}

/**
 * Snapchat-style alternating status cue for a 2-minute replayable whisp: keeps
 * the hollow regular whisp glyph stationary while vertically sliding the label
 * between "You opened · <time>" and "Hold to replay" inside clipped bounds.
 */
@Composable
private fun HoldToReplayLine(kind: MediaKind?, time: String) {
    val ash = MaterialTheme.colorScheme.onSurfaceVariant
    val ambient = WhispTheme.ambientMotion
    var showHint by remember(time) { mutableStateOf(false) }
    LaunchedEffect(ambient) {
        if (!ambient) return@LaunchedEffect
        while (true) {
            delay(3_000)
            showHint = !showHint
        }
    }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        ReceiptGlyph(kind, sentByMe = false, opened = true)
        Box(modifier = Modifier.clipToBounds()) {
            AnimatedContent(
                targetState = showHint,
                transitionSpec = {
                    (slideInVertically(tween(240)) { it } + fadeIn(tween(180))) togetherWith
                        (slideOutVertically(tween(240)) { -it } + fadeOut(tween(140)))
                },
                label = "hold-to-replay",
            ) { hint ->
                Text(
                    text = if (hint) {
                        stringResource(R.string.activity_hold_to_replay)
                    } else {
                        "${stringResource(R.string.activity_you_opened)} · $time"
                    },
                    color = ash,
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/** A red pill at the row's leading edge of a failed send, outside the avatar's bounds. */
private fun Modifier.failedAccent(color: Color): Modifier = drawBehind {
    val width = 4.dp.toPx()
    val height = 36.dp.toPx()
    drawRoundRect(
        color = color,
        topLeft = Offset(-12.dp.toPx(), (size.height - height) / 2),
        size = Size(width, height),
        cornerRadius = CornerRadius(width / 2),
    )
}

@Composable
fun GroupRow(
    group: GroupSummary,
    index: Int,
    count: Int,
    now: Instant,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    /** The accessibility action that sends the group a whisp. */
    onSend: () -> Unit = {},
) {
    val unread = group.unreadCount.toInt()
    val shapes = ListItemDefaults.segmentedShapes(index = index, count = count)
    val sendLabel = stringResource(R.string.friends_swipe_send)
    val moreLabel = stringResource(R.string.friends_more_actions)
    Box(
        modifier = modifier.semantics {
            customActions = listOf(
                CustomAccessibilityAction(sendLabel) { onSend(); true },
                CustomAccessibilityAction(moreLabel) { onLongClick(); true },
            )
        },
    ) {
        SegmentedListItem(
            verticalAlignment = Alignment.CenterVertically,
            onClick = onClick,
            onLongClick = onLongClick,
            onLongClickLabel = moreLabel,
            shapes = shapes,
            colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surface),
            leadingContent = {
                GroupEmberAvatar(group.memberAvatars, AvatarRing.None, size = 52.dp)
            },
            supportingContent = { GroupActivityLine(group, now) },
        ) {
            Text(
                group.name,
                style = if (unread > 0) MaterialTheme.typography.titleMediumEmphasized else MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** A group's line: "New photo", "Sent · 6h ago", "They opened · 2m ago", "You opened · 15m ago", or "5 members" before anything was sent. */
@Composable
fun GroupActivityLine(group: GroupSummary, now: Instant) {
    val ash = MaterialTheme.colorScheme.onSurfaceVariant
    val at = group.lastMessageAt
    val kind = group.lastMediaKind
    when {
        group.unreadCount > 0u -> UnreadLine(group.unreadCount.toInt(), kind, at?.relativeToNow(now))
        at == null -> Text(
            pluralStringResource(R.plurals.group_members, group.memberCount.toInt(), group.memberCount.toInt()),
            color = ash,
            style = MaterialTheme.typography.bodyMedium,
        )
        group.lastSentByMe -> StatusRow(
            leading = { ReceiptGlyph(kind, sentByMe = true, opened = group.lastOpenedByAll) },
            text = stringResource(if (group.lastOpenedByAll) R.string.activity_they_opened else R.string.activity_sent),
            time = at.relativeToNow(now),
            color = ash,
            kind = kind,
        )
        else -> StatusRow(
            leading = { ReceiptGlyph(kind, sentByMe = false, opened = true) },
            text = stringResource(R.string.activity_you_opened),
            time = at.relativeToNow(now),
            color = ash,
            kind = kind,
        )
    }
}

// ---------------------------------------------------------------- Status grammar

/**
 * This friend with their newest unread direct whisp as the latest activity, so
 * unread items take precedence over sent or opened receipts. Pending and failed sends keep their line.
 */
fun Friend.showingUnread(newest: InboxItem?): Friend {
    if (unreadCount == 0u || newest == null) return this
    return when (val latest = activity) {
        is FriendActivity.Sending, is FriendActivity.SendFailed -> this
        is FriendActivity.Received if latest.unread -> this
        else -> copy(activity = FriendActivity.Received(newest.mediaKind, newest.receivedAt, unread = true, replayed = false))
    }
}

@Composable
private fun StatusGlyph(icon: ImageVector, tint: Color) {
    Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
}

/**
 * What last happened between you and this friend, in the status grammar (spec
 * 3.1): solid means unopened, outlined means opened. A paused send
 * reads "Send paused · Tap to retry"; the row's tap retries.
 */
@Composable
fun ActivityLine(
    activity: FriendActivity?,
    now: Instant,
    needsUpdate: Boolean = false,
) {
    val ash = MaterialTheme.colorScheme.onSurfaceVariant
    val received = activity as? FriendActivity.Received
    when {
        // Unseen whisps outrank everything; then whether they can receive at all.
        received?.unread == true -> Unit
        needsUpdate -> {
            StatusRow(
                leading = { StatusGlyph(Icons.Rounded.Download, ash) },
                text = stringResource(R.string.activity_needs_update),
                color = ash,
            )
            return
        }
    }
    when (activity) {
        is FriendActivity.Sending -> StatusRow(
            leading = {
                when (activity.state) {
                    PendingSendState.BLOCKED -> StatusGlyph(Icons.Rounded.PauseCircle, ash)
                    PendingSendState.UPLOADING -> LoadingIndicator(Modifier.size(20.dp), color = MaterialTheme.colorScheme.onSurface)
                    PendingSendState.RETRYING, PendingSendState.DELIVERING ->
                        LoadingIndicator(Modifier.size(20.dp), color = ash)
                }
            },
            text = stringResource(
                when (activity.state) {
                    PendingSendState.UPLOADING, PendingSendState.DELIVERING -> R.string.activity_sending
                    PendingSendState.RETRYING -> R.string.outbox_retrying
                    PendingSendState.BLOCKED -> R.string.activity_paused_retry
                },
            ),
            color = ash,
        )
        is FriendActivity.SendFailed -> StatusRow(
            leading = { StatusGlyph(Icons.Rounded.Error, MaterialTheme.colorScheme.error) },
            text = stringResource(
                if (activity.failure == FailureReason.NOT_DELIVERED) R.string.activity_not_delivered else R.string.activity_failed,
            ),
            color = MaterialTheme.colorScheme.error,
            bold = true,
        )
        is FriendActivity.Sent -> if (activity.replayed) {
            StatusRow(
                leading = { StatusGlyph(Icons.Rounded.Replay, receiptInk(activity.mediaKind)) },
                text = stringResource(R.string.activity_replayed),
                time = activity.at.relativeToNow(now),
                color = ash,
                kind = activity.mediaKind,
            )
        } else {
            StatusRow(
                leading = { ReceiptGlyph(activity.mediaKind, sentByMe = true, opened = activity.opened) },
                text = stringResource(if (activity.opened) R.string.activity_they_opened else R.string.activity_sent),
                time = activity.at.relativeToNow(now),
                color = ash,
                kind = activity.mediaKind,
            )
        }
        is FriendActivity.Received -> when {
            activity.unread -> UnreadLine(1, activity.mediaKind, activity.at.relativeToNow(now))
            activity.replayed -> StatusRow(
                leading = { StatusGlyph(Icons.Rounded.Replay, receiptInk(activity.mediaKind)) },
                text = stringResource(R.string.activity_replayed),
                kind = activity.mediaKind,
                time = activity.at.relativeToNow(now),
                color = ash,
            )
            else -> StatusRow(
                leading = { ReceiptGlyph(activity.mediaKind, sentByMe = false, opened = true) },
                text = stringResource(R.string.activity_you_opened),
                kind = activity.mediaKind,
                time = activity.at.relativeToNow(now),
                color = ash,
            )
        }
        null -> Text(stringResource(R.string.activity_none), color = ash, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun UnreadLine(count: Int, kind: MediaKind?, time: String?) {
    val label = when (kind) {
        MediaKind.PHOTO -> R.plurals.activity_new_photos
        MediaKind.VIDEO -> R.plurals.activity_new_videos
        null -> R.plurals.activity_new_whisps
    }
    StatusRow(
        leading = { ReceiptGlyph(kind, sentByMe = false, opened = false) },
        text = pluralStringResource(label, count, count),
        time = time,
        color = receiptInk(kind),
        bold = true,
    )
}

@Composable
private fun StatusRow(
    leading: @Composable () -> Unit,
    text: String,
    color: Color,
    time: String? = null,
    bold: Boolean = false,
    kind: MediaKind? = null,
) {
    val mediaLabel = when (kind) {
        MediaKind.PHOTO -> stringResource(R.string.history_photo)
        MediaKind.VIDEO -> stringResource(R.string.history_video)
        null -> null
    }
    // At accessibility sizes the middle-dot phrase would break mid-time: the time gets its own line.
    val stacked = time != null && LocalDensity.current.fontScale >= 1.5f
    val lineHeight = with(LocalDensity.current) { MaterialTheme.typography.bodyMedium.lineHeight.toDp() }
    Row(
        verticalAlignment = if (stacked) Alignment.Top else Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // Stacked, the glyph stays beside the first line rather than between the two.
        val glyph = if (stacked) Modifier.height(lineHeight) else Modifier
        Box(
            modifier = if (mediaLabel == null) glyph else glyph.semantics { contentDescription = mediaLabel },
            contentAlignment = Alignment.Center,
        ) { leading() }
        // The time is always ash: only the status itself carries the accent (spec 3.1).
        val ash = MaterialTheme.colorScheme.onSurfaceVariant
        Column {
            Text(
                text = buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = if (bold) FontWeight.SemiBold else null)) { append(text) }
                    if (time != null && !stacked) withStyle(SpanStyle(color = ash)) { append(" · $time") }
                },
                color = color,
                style = MaterialTheme.typography.bodyMedium,
            )
            if (stacked && time != null) {
                Text(time, color = ash, style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

// ---------------------------------------------------------------- Needs attention

@Composable
fun recipientsLabel(item: OutboxItem, state: FriendsUiState): String {
    val group = item.groupId?.let { id -> state.groups.firstOrNull { it.id == id } }
    if (group != null) return group.name
    val names = item.recipientIds.map { state.nameOf(it) ?: stringResource(R.string.inbox_unknown_sender) }
    return when {
        names.size <= 2 -> names.joinToString(", ")
        else -> pluralStringResource(R.plurals.outbox_and_more, names.size - 2, names.take(2).joinToString(", "), names.size - 2)
    }
}

/**
 * A send that stopped: paused (calm, can retry), waiting on a recipient's update
 * (calm, nothing to retry until they update) or failed (error). The hero glyph
 * sits on a Sunny. Paused offers Retry; failed offers Dismiss (Got it when
 * waiting on an update), since the core only clears finished or failed sends.
 */
@Composable
fun AttentionCard(
    item: OutboxItem,
    recipients: String,
    /** Every recipient's name, for "needs update" copy; empty when any is unknown. */
    names: List<String>,
    onRetry: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val status = item.status
    val failure = when (status) {
        is OutboxStatus.Blocked -> status.failure
        is OutboxStatus.Failed -> status.failure
        else -> null
    }
    // Retrying can't help until the recipient updates whisp: no Retry, the update glyph.
    val needsUpdate = failure == FailureReason.RECIPIENT_UPDATE_REQUIRED
    val paused = status is OutboxStatus.Blocked
    val canRetry = paused && !needsUpdate
    val scheme = MaterialTheme.colorScheme
    // Paused is calm, not tertiary: in whisp's scheme tertiary is the accent ink.
    val (container, content) = if (paused || needsUpdate) {
        scheme.secondaryContainer to scheme.onSecondaryContainer
    } else {
        scheme.errorContainer to scheme.onErrorContainer
    }
    val resources = LocalResources.current
    Card(
        shape = MaterialTheme.shapes.extraLargeIncreased,
        colors = CardDefaults.cardColors(containerColor = container, contentColor = content),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(44.dp)
                        .background(content, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        when {
                            needsUpdate -> Icons.Rounded.Download
                            canRetry -> Icons.Rounded.Pause
                            else -> Icons.Rounded.PriorityHigh
                        },
                        contentDescription = null,
                        tint = container,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(Modifier.width(14.dp))
                Text(
                    stringResource(R.string.outbox_to, recipients),
                    style = MaterialTheme.typography.titleMediumEmphasized,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Spacer(Modifier.height(10.dp))
            Text(
                failure?.let { FailureCopy.send(resources, it, paused = paused, names = names) }
                    ?: stringResource(if (paused) R.string.outbox_blocked else R.string.outbox_failed),
                style = MaterialTheme.typography.bodyMedium,
            )
            Spacer(Modifier.height(16.dp))
            Row(
                horizontalArrangement = Arrangement.End,
                modifier = Modifier.fillMaxWidth(),
            ) {
                // The core only clears a send that finished or failed: a paused one offers Retry alone.
                if (canRetry) {
                    FilledTonalButton(
                        onClick = onRetry,
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.filledTonalButtonColors(containerColor = content, contentColor = container),
                    ) { Text(stringResource(R.string.outbox_retry)) }
                } else {
                    OutlinedButton(
                        onClick = onDismiss,
                        shapes = ButtonDefaults.shapes(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = content),
                    ) { Text(stringResource(if (needsUpdate) R.string.outbox_got_it else R.string.outbox_dismiss)) }
                }
            }
        }
    }
}

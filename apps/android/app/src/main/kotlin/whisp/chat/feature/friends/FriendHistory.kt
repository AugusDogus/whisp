package whisp.chat.feature.friends

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.isRenderEffectSupported
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import java.text.NumberFormat
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import whisp.chat.R
import whisp.chat.core.Friend
import whisp.chat.core.FriendHistoryEntry
import whisp.chat.core.FriendHistoryPage
import whisp.chat.core.HistoryFilter
import whisp.chat.core.MediaKind
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError
import whisp.chat.data.message
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.components.ReceivedGlyph
import whisp.chat.ui.components.SentGlyph
import whisp.chat.ui.components.frostedCapsule
import whisp.chat.ui.theme.Oklch
import whisp.chat.ui.theme.SignalHue
import whisp.chat.ui.theme.WhispTheme

@Composable
internal fun FriendHistoryScreen(
    friend: Friend,
    source: HistorySource,
    active: Boolean = true,
    initialFilter: HistoryFilter = HistoryFilter.ALL,
    onSend: (() -> Unit)? = null,
) {
    val pages = remember(friend.id) {
        mutableStateMapOf<HistoryFilter, FriendHistoryPage>().apply {
            source.cached(friend.id)?.let { put(HistoryFilter.ALL, it) }
        }
    }
    var filter by remember(friend.id) { mutableStateOf(initialFilter) }
    var error by remember(friend.id) { mutableStateOf<UiError?>(null) }
    var loading by remember(friend.id) { mutableStateOf(pages[initialFilter] == null) }
    var request by remember(friend.id) { mutableIntStateOf(0) }
    var older by remember(friend.id) { mutableStateOf(false) }
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateAsState().value.isAtLeast(Lifecycle.State.RESUMED)

    fun publish(selection: HistoryFilter, page: FriendHistoryPage) {
        pages[selection] = page
        if (selection == HistoryFilter.ALL && page.nextCursor == null) {
            val (sent, received) = page.entries.partition { it.sentByMe }
            pages[HistoryFilter.SENT] = page.copy(entries = sent)
            pages[HistoryFilter.RECEIVED] = page.copy(entries = received)
        }
    }

    // One owner for reloads, older pages and refreshes. Paging or switching
    // filters cancels a poll even if its optional icon work is still running.
    LaunchedEffect(friend.id, request, resumed, active) {
        if (!active || !resumed) return@LaunchedEffect
        val selection = filter
        var immediate = loading || request == 0
        while (isActive) {
            if (!immediate) delay(5_000)
            val previous = pages[selection]
            val append = older && previous?.nextCursor != null
            val response = if (previous == null || append) {
                source.load(friend.id, selection, previous?.nextCursor)
            } else {
                source.refresh(friend.id, selection, previous)
            }
            ensureActive()
            if (selection != filter) return@LaunchedEffect
            when (response) {
                is CoreOutcome.Success -> {
                    val next = response.value
                    val page = if (append && previous != null) {
                        next.copy(entries = previous.entries + next.entries, observedAt = previous.observedAt)
                    } else next
                    publish(selection, page)
                    loading = false
                    older = false
                    error = null
                    if (page.entries.any { it.markerPending }) {
                        val resolved = source.media(friend.id, page)
                        ensureActive()
                        if (selection == filter && resolved is CoreOutcome.Success) publish(selection, resolved.value)
                    }
                }
                is CoreOutcome.Failure -> {
                    loading = false
                    if (response.error == UiError.Gone || response.error == UiError.SignedOut) pages.clear()
                    if (append || pages[selection] == null) {
                        error = response.error
                        return@LaunchedEffect
                    }
                }
            }
            immediate = false
        }
    }
    FriendHistoryContent(
        friend, pages[filter], loading, error, onSend = onSend,
        filter = filter, totals = pages[filter] ?: pages.values.firstOrNull(),
        onSelect = { selection ->
            if (selection != filter) {
                filter = selection
                loading = pages[selection] == null
                older = false
                error = null
                request++
            }
        },
        onNext = {
            if (!loading) {
                older = pages[filter]?.nextCursor != null
                loading = true
                error = null
                request++
            }
        },
    )
}

@Composable
internal fun FriendHistoryContent(
    friend: Friend,
    page: FriendHistoryPage?,
    loading: Boolean,
    error: UiError?,
    onNext: () -> Unit,
    filter: HistoryFilter,
    onSelect: (HistoryFilter) -> Unit,
    totals: FriendHistoryPage? = page,
    today: LocalDate = LocalDate.now(),
    onSend: (() -> Unit)?,
) {
    val zone = ZoneId.systemDefault()
    val entries = page?.entries.orEmpty()
    val ink = WhispTheme.signalInk
    val senders = remember(ink) { SenderColors.from(ink) }
    var showFilters by remember(friend.id) { mutableStateOf(filter != HistoryFilter.ALL) }
    var expandedId by remember(friend.id, filter) { mutableStateOf<String?>(null) }
    val surface = MaterialTheme.colorScheme.surface
    val backdrop = rememberLayerBackdrop {
        // Blur the whole page surface so sharp receipts can't show through transparent pixels.
        drawRect(surface)
        if (isRenderEffectSupported()) drawContent()
    }
    Scaffold(
        modifier = Modifier.background(surface)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top)),
        containerColor = surface,
        bottomBar = {
            Box(
                Modifier.fillMaxWidth().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                    .padding(vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Button(
                    onClick = { onSend?.invoke() },
                    enabled = onSend != null,
                    modifier = Modifier.heightIn(min = 50.dp)
                        .frostedCapsule(backdrop, blurRadius = 3.5.dp, tintAlpha = 0.28f),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Transparent, contentColor = ink, disabledContainerColor = Color.Transparent,
                    ),
                    contentPadding = PaddingValues(horizontal = 22.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(21.dp))
                    Text(
                        stringResource(R.string.friends_send_whisp), Modifier.padding(start = 8.dp),
                        fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
    ) { insets ->
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.padding(horizontal = 18.dp)) {
                HistoryHeader(friend, totals, showFilters) {
                    showFilters = !showFilters
                    if (!showFilters && filter != HistoryFilter.ALL) onSelect(HistoryFilter.ALL)
                }
                if (showFilters) DirectionPicker(filter, onSelect)
            }
            androidx.compose.runtime.key(filter) {
                val list = rememberLazyListState()
                if (!loading && error == null && page?.nextCursor != null) {
                    LaunchedEffect(page.nextCursor) {
                        snapshotFlow {
                            list.firstVisibleItemIndex > 0 &&
                                (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) >= entries.size - 6
                        }.first { it }
                        onNext()
                    }
                }
                LazyColumn(
                    state = list,
                    // Pages arrive newest first. Anchor entry zero at the bottom as older pages append.
                    reverseLayout = true,
                    verticalArrangement = if (entries.isEmpty()) Arrangement.Top else Arrangement.Bottom,
                    // Scroll under the capsule, with the newest receipt fully above it at rest.
                    contentPadding = PaddingValues(
                        start = 8.dp, end = 8.dp, top = 12.dp, bottom = insets.calculateBottomPadding() + 16.dp,
                    ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.weight(1f).fillMaxWidth().layerBackdrop(backdrop),
                ) {
                    if (page != null && entries.isEmpty()) item {
                        val message = when (filter) {
                            HistoryFilter.ALL -> R.string.history_empty
                            HistoryFilter.SENT -> R.string.history_empty_sent
                            HistoryFilter.RECEIVED -> R.string.history_empty_received
                        }
                        Text(stringResource(message), Modifier.padding(vertical = 32.dp), textAlign = TextAlign.Center)
                    }
                    itemsIndexed(entries, key = { _, entry -> entry.id }) { i, entry ->
                        val day = entry.sentAt.atZone(zone).toLocalDate()
                        val older = entries.getOrNull(i + 1)
                        val newer = entries.getOrNull(i - 1)
                        val startsDay = older?.sentAt?.atZone(zone)?.toLocalDate() != day
                        Column {
                            if (startsDay) DayLabel(day, today)
                            Receipt(
                                entry, zone, friend.name, senders,
                                showSender = startsDay || older?.sentByMe != entry.sentByMe,
                                endsGroup = newer?.sentByMe != entry.sentByMe || newer.sentAt.atZone(zone).toLocalDate() != day,
                                expanded = expandedId == entry.id,
                                onToggle = { expandedId = if (expandedId == entry.id) null else entry.id },
                            )
                        }
                    }
                    item {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            when {
                                loading -> CircularProgressIndicator()
                                error != null -> {
                                    Text(error.message(), textAlign = TextAlign.Center)
                                    TextButton(onClick = onNext) { Text(stringResource(R.string.action_try_again)) }
                                }
                                page?.nextCursor != null -> TextButton(onClick = onNext) { Text(stringResource(R.string.history_older)) }
                                entries.isNotEmpty() -> Text(
                                    stringResource(R.string.history_summary), style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HistoryHeader(
    friend: Friend, totals: FriendHistoryPage?, showFilters: Boolean, onToggleFilters: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        val ring = if (friend.unreadCount > 0u) Modifier.border(2.dp, WhispTheme.brand.signal, CircleShape) else Modifier
        Avatar(friend.name, friend.id, friend.imageUrl, modifier = ring.padding(4.dp), size = 46.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                friend.name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() },
            )
            if (totals != null) {
                val numbers = NumberFormat.getIntegerInstance()
                Text(
                    stringResource(R.string.history_totals, numbers.format(totals.sent.toLong()), numbers.format(totals.received.toLong())),
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(onClick = onToggleFilters) {
            val label = if (showFilters) R.string.history_hide_filters else R.string.history_show_filters
            Icon(Icons.Rounded.FilterList, stringResource(label))
        }
    }
}

@Composable
private fun DirectionPicker(filter: HistoryFilter, onSelect: (HistoryFilter) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.selectableGroup().background(colors.surfaceContainer, CircleShape).padding(4.dp)) {
        for (direction in HistoryFilter.entries) {
            val selected = filter == direction
            val label = when (direction) {
                HistoryFilter.ALL -> R.string.history_all
                HistoryFilter.SENT -> R.string.activity_sent
                HistoryFilter.RECEIVED -> R.string.activity_received
            }
            Box(
                Modifier.weight(1f).heightIn(min = 40.dp).clip(CircleShape)
                    .background(if (selected) colors.surfaceBright else colors.surfaceContainer)
                    .selectable(selected, role = Role.Tab, onClick = { onSelect(direction) }),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    stringResource(label), textAlign = TextAlign.Center, style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold, color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun DayLabel(date: LocalDate, today: LocalDate) {
    val label = when (date) {
        today -> stringResource(R.string.history_today)
        today.minusDays(1) -> stringResource(R.string.history_yesterday)
        else -> date.format(DateTimeFormatter.ofPattern("EEEE"))
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp).padding(top = 10.dp).semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HorizontalDivider(Modifier.weight(1f))
        Text(
            stringResource(R.string.history_day, label, date.format(DateTimeFormatter.ofPattern("MMM d"))),
            style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        HorizontalDivider(Modifier.weight(1f))
    }
}

private data class SenderColors(val you: Color, val friend: Color) {
    companion object {
        // Rotate the text ink to preserve its contrast. Move the pair together if one would read as an error.
        fun from(ink: Color): SenderColors {
            val hue = Oklch.of(ink).h
            val you = (hue + 270f) % 360f
            val turn = if (you % 180f in SignalHue.ERROR_RED) 54f - you % 180f - 90f else -90f
            return SenderColors(Oklch.turn(ink, turn), Oklch.turn(ink, turn + 180f))
        }
    }
}

@Composable
private fun Receipt(
    entry: FriendHistoryEntry, zone: ZoneId, friendName: String, senders: SenderColors,
    showSender: Boolean, endsGroup: Boolean, expanded: Boolean, onToggle: () -> Unit,
) {
    val opened = entry.openedAt
    val sender = if (entry.sentByMe) stringResource(R.string.history_you) else friendName
    val tint = if (entry.sentByMe) senders.you else senders.friend
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val time = remember(context) { DateFormat.getTimeFormat(context) }
    val sent = time.format(Date.from(entry.sentAt))
    val status = stringResource(if (opened == null) R.string.history_unopened else R.string.activity_opened)
    val kind = when (entry.mediaKind) {
        MediaKind.PHOTO -> stringResource(R.string.history_photo)
        MediaKind.VIDEO -> stringResource(R.string.history_video)
        null -> null
    }
    val times = if (!expanded) null else if (opened == null) {
        stringResource(R.string.history_sent_at, sent)
    } else {
        val date = opened.atZone(zone).toLocalDate()
        val prefix = if (date == entry.sentAt.atZone(zone).toLocalDate()) "" else date.format(DateTimeFormatter.ofPattern("MMM d, "))
        stringResource(R.string.history_opened, sent, prefix + time.format(Date.from(opened)))
    }
    val details = if (times != null && kind != null) "$kind · $times" else times
    val description = stringResource(R.string.history_receipt, sender, sent, if (kind == null) status else "$kind, $status")
    val action = stringResource(if (expanded) R.string.history_hide_times else R.string.history_show_times)
    // The corners at a shared edge must fit inside the inset of the continuous sender line.
    val top = if (showSender) 16.dp else 10.dp
    val bottom = if (endsGroup) 16.dp else 10.dp
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(top, top, bottom, bottom))
            .background(if (expanded) colors.surfaceContainer else Color.Transparent)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onToggle)
            .semantics { contentDescription = if (details == null) description else "$sender, $status, $details" }
            .padding(horizontal = 10.dp)
            .padding(top = if (showSender) 8.dp else 0.dp, bottom = if (endsGroup) 8.dp else 0.dp),
    ) {
        if (showSender) {
            Row(Modifier.padding(bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    sender, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Medium, color = tint,
                )
                Text(
                    sent, style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    color = colors.onSurfaceVariant,
                )
            }
        }
        Column(
            Modifier.fillMaxWidth().drawBehind {
                val width = 1.dp.toPx()
                val x = if (layoutDirection == LayoutDirection.Ltr) width / 2 else size.width - width / 2
                drawLine(tint, Offset(x, 0f), Offset(x, size.height), width)
            }.padding(start = 10.dp),
        ) {
            Row(
                Modifier.heightIn(min = if (showSender) 28.dp else 48.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (entry.sentByMe) {
                    SentGlyph(opened = opened != null, kind = entry.mediaKind)
                } else {
                    ReceivedGlyph(unread = opened == null, kind = entry.mediaKind)
                }
                Text(
                    status, style = MaterialTheme.typography.bodyMedium, fontSize = 15.sp,
                    fontWeight = if (opened == null) FontWeight.SemiBold else FontWeight.Normal,
                )
            }
            if (details != null) {
                Text(
                    details, Modifier.padding(top = 2.dp, bottom = if (endsGroup) 4.dp else 8.dp),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

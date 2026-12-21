package whisp.chat.feature.friends

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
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
import kotlinx.coroutines.ensureActive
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
import whisp.chat.data.CoreOutcome
import whisp.chat.data.UiError
import whisp.chat.data.message
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.theme.Oklch
import whisp.chat.ui.theme.SignalHue
import whisp.chat.ui.theme.WhispTheme

@Composable
internal fun FriendHistoryScreen(
    friend: Friend,
    load: suspend (String, HistoryFilter, String?) -> CoreOutcome<FriendHistoryPage>,
) {
    val pages = remember(friend.id) { mutableStateMapOf<HistoryFilter, FriendHistoryPage>() }
    var filter by remember(friend.id) { mutableStateOf(HistoryFilter.ALL) }
    var error by remember(friend.id) { mutableStateOf<UiError?>(null) }
    var loading by remember(friend.id) { mutableStateOf(true) }
    var request by remember(friend.id) { mutableIntStateOf(0) }
    LaunchedEffect(friend.id, request) {
        if (!loading) return@LaunchedEffect
        val selection = filter
        val previous = pages[selection]
        val result = load(friend.id, selection, previous?.nextCursor)
        ensureActive()
        if (filter != selection) return@LaunchedEffect
        when (result) {
            is CoreOutcome.Success -> {
                val next = result.value
                pages[selection] = next.copy(entries = previous?.entries.orEmpty() + next.entries)
                // A partial first page can miss every receipt in one direction.
                if (selection == HistoryFilter.ALL && previous == null && next.nextCursor == null) {
                    val (sent, received) = next.entries.partition { it.sentByMe }
                    pages[HistoryFilter.SENT] = next.copy(entries = sent)
                    pages[HistoryFilter.RECEIVED] = next.copy(entries = received)
                }
            }
            is CoreOutcome.Failure -> error = result.error
        }
        loading = false
    }
    FriendHistoryContent(
        friend, pages[filter], loading, error,
        filter = filter, totals = pages[filter] ?: pages.values.firstOrNull(),
        onSelect = { selection ->
            if (selection != filter) {
                filter = selection
                loading = pages[selection] == null
                error = null
                request++
            }
        },
        onNext = {
            loading = true
            error = null
            request++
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
) {
    val zone = ZoneId.systemDefault()
    val entries = page?.entries.orEmpty()
    val ink = WhispTheme.signalInk
    val senders = remember(ink) { SenderColors.from(ink) }
    var showFilters by remember(friend.id) { mutableStateOf(filter != HistoryFilter.ALL) }
    var expandedId by remember(friend.id, filter) { mutableStateOf<String?>(null) }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Column(Modifier.padding(horizontal = 18.dp)) {
                HistoryHeader(friend, totals, showFilters) {
                    showFilters = !showFilters
                    if (!showFilters && filter != HistoryFilter.ALL) onSelect(HistoryFilter.ALL)
                }
                if (showFilters) DirectionPicker(filter, onSelect)
            }
            androidx.compose.runtime.key(filter) {
                LazyColumn(
                    // Pages arrive newest first. Anchor entry zero at the bottom as older pages append.
                    reverseLayout = true,
                    verticalArrangement = if (entries.isEmpty()) Arrangement.Top else Arrangement.Bottom,
                    contentPadding = PaddingValues(start = 8.dp, end = 8.dp, top = 12.dp, bottom = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxSize(),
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

// Both silhouettes use the same 28-unit view box as the iOS receipts.
private val sentGlyph = PathParser().parsePathString(
    "M4.1 4.9 Q3.1 2.1 6 3.2 L24 12.65 Q26.5 14 24 15.35 L6 24.8 " +
        "Q3.1 25.9 4.1 23.1 L8.2 15.2 Q8.8 14 8.2 12.8 Z",
).toPath()
private val receivedGlyph = PathParser().parsePathString(
    "M14 2.1 Q15.95 2.1 17.75 3.9 L24.1 10.25 Q27.85 14 24.1 17.75 L17.75 24.1 " +
        "Q14 27.85 10.25 24.1 L3.9 17.75 Q0.15 14 3.9 10.25 L10.25 3.9 Q12.05 2.1 14 2.1 Z",
).toPath()
private val receiptOutline = Stroke(width = 2.85f, join = StrokeJoin.Round)

@Composable
private fun ReceiptGlyph(entry: FriendHistoryEntry) {
    val glyph = if (entry.sentByMe) sentGlyph else receivedGlyph
    val ink = WhispTheme.brand.signal
    Canvas(Modifier.size(18.dp)) {
        scale(size.minDimension / 28f, pivot = Offset.Zero) {
            if (entry.openedAt == null) drawPath(glyph, ink)
            drawPath(glyph, ink, style = receiptOutline)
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
    val details = if (!expanded) null else if (opened == null) {
        stringResource(R.string.history_sent_at, sent)
    } else {
        val date = opened.atZone(zone).toLocalDate()
        val prefix = if (date == entry.sentAt.atZone(zone).toLocalDate()) "" else date.format(DateTimeFormatter.ofPattern("MMM d, "))
        stringResource(R.string.history_opened, sent, prefix + time.format(Date.from(opened)))
    }
    val description = stringResource(R.string.history_receipt, sender, sent, status)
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
                ReceiptGlyph(entry)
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

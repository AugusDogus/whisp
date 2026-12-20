package whisp.chat.feature.friends

import android.text.format.DateFormat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
import whisp.chat.ui.theme.WhispTheme

@Composable
internal fun FriendHistoryScreen(
    friend: Friend,
    load: suspend (String, HistoryFilter, String?) -> CoreOutcome<FriendHistoryPage>,
    onDismiss: () -> Unit,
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
        friend, pages[filter], loading, error, onDismiss = onDismiss,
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
    onDismiss: () -> Unit,
    filter: HistoryFilter,
    onSelect: (HistoryFilter) -> Unit,
    totals: FriendHistoryPage? = page,
    today: LocalDate = LocalDate.now(),
) {
    val zone = ZoneId.systemDefault()
    val entries = page?.entries.orEmpty()
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(horizontal = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            HistoryHeader(friend, totals, onDismiss)
            DirectionPicker(filter, onSelect)
            androidx.compose.runtime.key(filter) {
                LazyColumn(
                    contentPadding = PaddingValues(top = 4.dp, bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.fillMaxWidth(),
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
                        val first = entries.getOrNull(i - 1)?.sentAt?.atZone(zone)?.toLocalDate() != day
                        val last = entries.getOrNull(i + 1)?.sentAt?.atZone(zone)?.toLocalDate() != day
                        if (first) DayLabel(day, today)
                        Receipt(entry, zone, first, last)
                    }
                    item {
                        Column(Modifier.padding(top = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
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
private fun HistoryHeader(friend: Friend, totals: FriendHistoryPage?, onDismiss: () -> Unit) {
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
        FilledTonalIconButton(onClick = onDismiss) {
            Icon(Icons.AutoMirrored.Rounded.ArrowForward, stringResource(R.string.action_back), Modifier.size(20.dp))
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
    Row(
        Modifier.fillMaxWidth().padding(start = 3.dp, end = 3.dp, top = 18.dp, bottom = 10.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            when (date) {
                today -> stringResource(R.string.history_today)
                today.minusDays(1) -> stringResource(R.string.history_yesterday)
                else -> date.format(DateTimeFormatter.ofPattern("EEEE"))
            },
            style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
        )
        Text(
            date.format(DateTimeFormatter.ofPattern("MMM d")), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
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
    Canvas(Modifier.size(36.dp).padding(5.dp)) {
        scale(size.minDimension / 28f, pivot = Offset.Zero) {
            if (entry.openedAt == null) drawPath(glyph, ink)
            drawPath(glyph, ink, style = receiptOutline)
        }
    }
}

@Composable
private fun Receipt(entry: FriendHistoryEntry, zone: ZoneId, first: Boolean, last: Boolean) {
    val opened = entry.openedAt
    val unseen = !entry.sentByMe && opened == null
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val time = remember(context) { DateFormat.getTimeFormat(context) }
    val status = if (opened == null) {
        stringResource(R.string.history_unopened)
    } else {
        val date = opened.atZone(zone).toLocalDate()
        val prefix = if (date == entry.sentAt.atZone(zone).toLocalDate()) "" else date.format(DateTimeFormatter.ofPattern("MMM d, "))
        stringResource(R.string.history_opened, prefix + time.format(Date.from(opened)))
    }
    val top = if (first) 22.dp else 0.dp
    val bottom = if (last) 22.dp else 0.dp
    Column(
        Modifier.background(colors.surfaceContainer, RoundedCornerShape(top, top, bottom, bottom))
            .padding(horizontal = 14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 62.dp).semantics(mergeDescendants = true) {}.padding(vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ReceiptGlyph(entry)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    stringResource(if (entry.sentByMe) R.string.activity_sent else R.string.activity_received),
                    style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                )
                Text(
                    status,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (opened == null) FontWeight.SemiBold else FontWeight.Normal,
                    color = when {
                        unseen -> WhispTheme.signalInk
                        opened == null -> colors.onSurface
                        else -> colors.onSurfaceVariant
                    },
                )
            }
            Text(
                time.format(Date.from(entry.sentAt)), style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                color = colors.onSurfaceVariant,
            )
        }
        if (!last) HorizontalDivider(Modifier.padding(start = 48.dp), thickness = 0.5.dp)
    }
}

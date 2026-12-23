package whisp.chat.feature.friends

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.PhotoCamera
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.isRenderEffectSupported
import java.text.NumberFormat
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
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
import whisp.chat.ui.theme.LocalReduceMotion
import whisp.chat.ui.theme.WhispTheme

@Composable
internal fun FriendHistoryScreen(
    friend: Friend,
    source: HistorySource,
    active: Boolean = true,
    initialFilter: HistoryFilter = HistoryFilter.ALL,
    onSend: (() -> Unit)? = null,
    onProfile: (() -> Unit)? = null,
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
        friend, pages[filter], loading, error, onSend = onSend, onProfile = onProfile,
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
    onProfile: (() -> Unit)? = null,
) {
    val zone = ZoneId.systemDefault()
    val entries = page?.entries.orEmpty()
    val runs = remember(entries, zone) { historyRuns(entries, zone) }
    val list = key(filter) { rememberLazyListState() }
    val density = LocalDensity.current.density
    val still = LocalReduceMotion.current
    val collapse by remember(list, density, still) {
        derivedStateOf { list.layoutInfo.headerCollapse(density, still) }
    }
    var headerHeight by remember { mutableIntStateOf(0) }
    val currentDay by remember(list, runs, density) {
        derivedStateOf { list.layoutInfo.dayAtHeader(runs, headerHeight - 9 * density) }
    }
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
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
        containerColor = surface,
        topBar = {
            Box(Modifier.fillMaxWidth()) {
                Box(Modifier.matchParentSize().historyBackdrop(backdrop, surface))
                Column(
                    Modifier.padding(bottom = HistoryFade).onSizeChanged { headerHeight = it.height }
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top))
                        .padding(horizontal = 14.dp),
                ) {
                    HistoryHeader(friend, totals, collapse, currentDay, showFilters, onProfile) {
                        showFilters = !showFilters
                        if (!showFilters && filter != HistoryFilter.ALL) onSelect(HistoryFilter.ALL)
                    }
                    if (showFilters) DirectionPicker(filter, onSelect)
                }
            }
        },
        bottomBar = {
            Box(
                Modifier.fillMaxWidth()
                    .background(Brush.verticalGradient(0f to surface.copy(alpha = 0f), 0.53f to surface.copy(alpha = 0.68f), 1f to surface))
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom))
                    .padding(top = 35.dp, bottom = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Button(
                    onClick = { onSend?.invoke() },
                    enabled = onSend != null,
                    modifier = Modifier.heightIn(min = 50.dp),
                    elevation = ButtonDefaults.buttonElevation(defaultElevation = 3.dp),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                ) {
                    Icon(Icons.Rounded.PhotoCamera, contentDescription = null, modifier = Modifier.size(21.dp))
                    Text(
                        stringResource(R.string.friends_send_whisp), Modifier.padding(start = 9.dp),
                        fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        },
    ) { insets ->
        if (!loading && error == null && page?.nextCursor != null) {
            LaunchedEffect(list, page.nextCursor, runs.size) {
                snapshotFlow {
                    list.firstVisibleItemIndex > 0 &&
                        (list.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1) >= runs.size - 6
                }.first { it }
                onNext()
            }
        }
        // Keep the list inset independent of the collapsing bar. Measuring the bar here
        // feeds its changing height back into the distance from the oldest receipt.
        val statusBar = WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding()
        val header = HistoryBarHeight + HistoryFade + if (showFilters) HistoryFilterHeight else 0.dp
        LazyColumn(
            state = list,
            // Pages arrive newest first. Anchor entry zero at the bottom as older pages append.
            reverseLayout = true,
            verticalArrangement = if (entries.isEmpty()) Arrangement.Top else Arrangement.Bottom,
            // Scroll under the capsule, with the newest receipt fully above it at rest.
            contentPadding = PaddingValues(
                start = 16.dp, end = 16.dp, top = statusBar + header,
                bottom = insets.calculateBottomPadding() + 4.dp,
            ),
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.fillMaxSize().layerBackdrop(backdrop),
        ) {
            if (page != null && entries.isEmpty()) item {
                val message = when (filter) {
                    HistoryFilter.ALL -> R.string.history_empty
                    HistoryFilter.SENT -> R.string.history_empty_sent
                    HistoryFilter.RECEIVED -> R.string.history_empty_received
                }
                Text(stringResource(message), Modifier.padding(vertical = 32.dp), textAlign = TextAlign.Center)
            }
            itemsIndexed(runs, key = { _, run -> run.newest.id }) { index, run ->
                val first = runs.getOrNull(index + 1)?.day != run.day
                val last = runs.getOrNull(index - 1)?.day != run.day
                val id = run.newest.id
                Column {
                    if (first) DayLabel(run.day, today, hidden = currentDay == run.day && collapse > 0.5f)
                    Receipt(
                        run, zone, friend.name, first, last, expanded = expandedId == id,
                        onToggle = { expandedId = if (expandedId == id) null else id },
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

private val HistoryBarHeight = 86.dp
private val HistoryFade = 14.dp
private val HistoryFilterHeight = 48.dp

// In a reversed list the newest row starts at zero and the top edge is viewportEndOffset.
// Expand again at the oldest edge, where there is no earlier day to pin.
private fun LazyListLayoutInfo.headerCollapse(density: Float, still: Boolean): Float {
    val newest = visibleItemsInfo.firstOrNull() ?: return 0f
    val oldest = visibleItemsInfo.last()
    val fromBottom = if (newest.index == 0) -newest.offset / density else Float.MAX_VALUE
    val fromTop = if (oldest.index == totalItemsCount - 1) {
        (oldest.offset + oldest.size + afterContentPadding - viewportEndOffset) / density
    } else Float.MAX_VALUE
    val distance = minOf(fromBottom, 2 * fromTop)
    return if (still) {
        if (distance > 55f) 1f else 0f
    } else ((distance - 6f) / 94f).coerceIn(0f, 1f)
}

private fun LazyListLayoutInfo.dayAtHeader(runs: List<HistoryRun>, cut: Float): LocalDate? {
    val row = visibleItemsInfo.lastOrNull { it.index in runs.indices && viewportEndOffset - it.offset > cut } ?: return null
    val day = runs[row.index].day
    val startsDay = runs.getOrNull(row.index + 1)?.day != day
    return day.takeUnless { startsDay && viewportEndOffset - row.offset - row.size >= cut }
}

private fun Modifier.historyBackdrop(backdrop: LayerBackdrop, surface: Color): Modifier =
    graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val mask = Brush.verticalGradient(
                colors = listOf(Color.Black, Color.Transparent), startY = size.height - 22.dp.toPx(), endY = size.height,
            )
            onDrawWithContent {
                drawContent()
                drawRect(mask, blendMode = BlendMode.DstIn)
            }
        }
        .drawBackdrop(
            backdrop = backdrop, shape = { RectangleShape },
            effects = { blur(8.dp.toPx()) }, highlight = null, shadow = null,
            onDrawSurface = {
                drawRect(Brush.verticalGradient(listOf(surface.copy(alpha = 0.83f), surface.copy(alpha = 0.47f))))
            },
        )

@Composable
private fun HistoryHeader(
    friend: Friend, totals: FriendHistoryPage?, collapse: Float, currentDay: LocalDate?, showFilters: Boolean,
    onProfile: (() -> Unit)?, onToggleFilters: () -> Unit,
) {
    val size = lerp(50.dp, 36.dp, collapse)
    Row(
        Modifier.fillMaxWidth().heightIn(min = lerp(HistoryBarHeight, 64.dp, collapse)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val profile = if (onProfile == null) Modifier else Modifier.clickable(
            role = Role.Button, onClickLabel = stringResource(R.string.friend_view_profile), onClick = onProfile,
        )
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(24.dp)).then(profile).heightIn(min = 48.dp).padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val ring = if (friend.unreadCount > 0u) Modifier.border(2.dp, WhispTheme.brand.signal, CircleShape) else Modifier
            Avatar(friend.name, friend.id, friend.imageUrl, modifier = ring.padding(4.dp), size = size)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    friend.name, fontSize = (23 - 4 * collapse).sp, lineHeight = (28 - 5 * collapse).sp,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                if (totals != null && collapse < 0.5f) {
                    val numbers = NumberFormat.getIntegerInstance()
                    Text(
                        stringResource(R.string.history_totals, numbers.format(totals.sent.toLong()), numbers.format(totals.received.toLong())),
                        modifier = Modifier.alpha(1 - 2 * collapse).heightIn(max = 21.dp * (1 - collapse)),
                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (currentDay != null && collapse > 0.5f) {
            Text(
                currentDay.format(DateTimeFormatter.ofPattern("EEE, MMM d")),
                Modifier.alpha(2 * collapse - 1).padding(end = 12.dp),
                fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = onToggleFilters) {
            val label = if (showFilters) R.string.history_hide_filters else R.string.history_show_filters
            val colors = MaterialTheme.colorScheme
            Box(
                Modifier.size(44.dp).background(if (showFilters) colors.primary else colors.surfaceContainerHighest, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Rounded.FilterList, stringResource(label), Modifier.size(22.dp),
                    tint = if (showFilters) colors.onPrimary else colors.onSurface,
                )
            }
        }
    }
}

@Composable
private fun DirectionPicker(filter: HistoryFilter, onSelect: (HistoryFilter) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.heightIn(min = HistoryFilterHeight).selectableGroup().background(colors.surfaceContainer, CircleShape).padding(4.dp)) {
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
private fun DayLabel(date: LocalDate, today: LocalDate, hidden: Boolean) {
    val label = when (date) {
        today -> stringResource(R.string.history_today)
        today.minusDays(1) -> stringResource(R.string.history_yesterday)
        else -> date.format(DateTimeFormatter.ofPattern("EEE"))
    }
    Text(
        stringResource(R.string.history_day, label, date.format(DateTimeFormatter.ofPattern("MMM d"))),
        modifier = Modifier.fillMaxWidth().alpha(if (hidden) 0f else 1f)
            .padding(start = 6.dp, top = 18.dp, bottom = 8.dp).semantics { heading() },
        style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

internal data class HistoryRun(val day: LocalDate, val entries: List<FriendHistoryEntry>) {
    val newest = entries.first()
}

// Keep the newest ID stable as older pages arrive. Never collapse unopened receipts.
internal fun historyRuns(entries: List<FriendHistoryEntry>, zone: ZoneId): List<HistoryRun> = buildList {
    var start = 0
    while (start < entries.size) {
        val newest = entries[start]
        val day = newest.sentAt.atZone(zone).toLocalDate()
        var end = start + 1
        while (newest.openedAt != null && end < entries.size) {
            val older = entries[end]
            if (older.openedAt == null || older.sentByMe != newest.sentByMe || older.sentAt.atZone(zone).toLocalDate() != day) break
            end++
        }
        add(HistoryRun(day, entries.subList(start, end)))
        start = end
    }
}

@Composable
private fun Receipt(
    run: HistoryRun, zone: ZoneId, friendName: String, first: Boolean, last: Boolean,
    expanded: Boolean, onToggle: () -> Unit,
) {
    val entry = run.newest
    val unopened = entry.openedAt == null
    val many = run.entries.size > 1
    val sender = if (entry.sentByMe) stringResource(R.string.history_you) else friendName
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val time = remember(context, zone) { DateFormat.getTimeFormat(context) }
    val end = time.format(Date.from(entry.sentAt))
    val start = time.format(Date.from(run.entries.last().sentAt))
    val sent = if (start == end) end else {
        // Avoid repeating AM/PM unless the range crosses noon.
        val period = end.takeLastWhile { !it.isDigit() }
        "${start.removeSuffix(period)}–$end"
    }
    val status = when {
        many -> stringResource(R.string.history_n_opened, run.entries.size)
        unopened -> stringResource(R.string.history_unopened)
        else -> stringResource(R.string.activity_opened)
    }
    val kind = entry.mediaKind?.takeIf { kind -> run.entries.all { it.mediaKind == kind } }
    val label = mediaLabel(kind)
    val description = stringResource(R.string.history_receipt, sender, sent, if (label == null) status else "$label, $status")
    val action = stringResource(if (expanded) R.string.history_hide_times else R.string.history_show_times)
    val top = if (first) 22.dp else 5.dp
    val bottom = if (last) 22.dp else 5.dp
    Column(
        Modifier.fillMaxWidth().padding(top = if (first) 0.dp else 2.dp)
            .clip(RoundedCornerShape(top, top, bottom, bottom))
            .background(if (expanded) colors.surfaceContainerHigh else colors.surfaceContainer)
            .clickable(role = Role.Button, onClickLabel = action, onClick = onToggle)
            .semantics { contentDescription = description }
            .padding(horizontal = 14.dp),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (entry.sentByMe) SentGlyph(opened = !unopened, kind = kind) else ReceivedGlyph(unread = unopened, kind = kind)
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(sender, maxLines = 1, overflow = TextOverflow.Ellipsis, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("·", color = colors.onSurfaceVariant)
                    Text(
                        status, fontSize = 14.sp, color = if (unopened) WhispTheme.signalInk else colors.onSurfaceVariant,
                        fontWeight = if (unopened) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
            Row(Modifier.widthIn(max = 160.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    sent, Modifier.weight(1f, fill = false), textAlign = TextAlign.End, style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    fontSize = 13.sp, color = colors.onSurfaceVariant,
                )
                if (many) Icon(
                    if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, contentDescription = null,
                    modifier = Modifier.size(18.dp), tint = colors.onSurfaceVariant,
                )
            }
        }
        if (expanded) {
            for (item in run.entries.asReversed()) {
                val sentAt = time.format(Date.from(item.sentAt))
                val opened = item.openedAt
                val times = if (opened == null) stringResource(R.string.history_sent_at, sentAt) else {
                    val day = opened.atZone(zone).toLocalDate()
                    val prefix = if (day == run.day) "" else day.format(DateTimeFormatter.ofPattern("MMM d, "))
                    stringResource(R.string.history_opened, sentAt, prefix + time.format(Date.from(opened)))
                }
                val media = mediaLabel(item.mediaKind)
                Text(
                    if (media == null) times else "$media · $times", Modifier.padding(start = 28.dp, bottom = 12.dp),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun mediaLabel(kind: MediaKind?): String? = when (kind) {
    MediaKind.PHOTO -> stringResource(R.string.history_photo)
    MediaKind.VIDEO -> stringResource(R.string.history_video)
    null -> null
}

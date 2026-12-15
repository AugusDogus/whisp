package whisp.chat.feature.camera

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarVisuals
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearWavyProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.ToggleButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import whisp.chat.R
import whisp.chat.feature.send.SendTarget
import whisp.chat.ui.components.Avatar
import whisp.chat.ui.theme.WhispTheme
import java.text.NumberFormat

/** The face size in the hearth pill, and how far faces overlap. */
private val HearthFaceSize = 24.dp
private val HearthOverlap = 8.dp

/**
 * A notice on the camera (spec 13.2): it takes the hearth pill's place at the top
 * leading corner, or drops in at the top center in review, never at the bottom
 * where the shutter and Send are. Queued and timed by a [SnackbarHostState];
 * [tone] picks its glyph.
 */
class CameraNotice(override val message: String, val tone: Tone) : SnackbarVisuals {
    enum class Tone {
        /** A send left: a plane. */
        Sending,

        /** Something finished, such as a save to Photos: a check. */
        Done,

        /** A send paused or failed, or a capture went wrong. */
        Problem,
    }

    override val actionLabel: String? get() = null
    override val withDismissAction: Boolean get() = false
    override val duration: SnackbarDuration get() = SnackbarDuration.Short
}

/** What the camera's top leading pill holds: the hearth, or a notice in its place. */
private sealed interface Leading {
    data object Hearth : Leading

    data class Notice(val visuals: SnackbarVisuals) : Leading
}

/** The camera's pill surface: a dark capsule that holds up on any viewfinder. */
private val PillColor = Color.Black.copy(alpha = 0.35f)

/**
 * The camera's top leading pill. Usually the hearth: up to three stacked faces of
 * who sent unopened whisps, then "3 new"; a tap opens the direct whisps, oldest
 * first, or Friends when only groups wait. A [notice] takes its place for a moment
 * and the capsule morphs from one to the other and back.
 */
@Composable
fun LeadingPill(hearth: Hearth, notice: SnackbarVisuals?, onOpenHearth: () -> Unit, modifier: Modifier = Modifier) {
    val leading = notice?.let { Leading.Notice(it) } ?: Leading.Hearth.takeIf { hearth.count > 0 }
    // Leaving, the pill keeps what it last held rather than going blank.
    var shown by remember { mutableStateOf<Leading>(Leading.Hearth) }
    if (leading != null) shown = leading
    val motion = MaterialTheme.motionScheme
    AnimatedVisibility(
        visible = leading != null,
        enter = fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), initialScale = 0.8f),
        exit = fadeOut(motion.fastEffectsSpec()) + scaleOut(targetScale = 0.8f),
        modifier = modifier,
    ) {
        val current = shown
        val names = hearth.faces.joinToString(", ") { it.name }.ifEmpty { stringResource(R.string.nav_friends) }
        val label = pluralStringResource(R.plurals.camera_hearth_label, hearth.count, hearth.count, names)
        Surface(
            onClick = onOpenHearth,
            enabled = current == Leading.Hearth,
            shape = CircleShape,
            color = PillColor,
            contentColor = Color.White,
            modifier = Modifier
                .heightIn(min = 48.dp)
                .then(
                    when (current) {
                        Leading.Hearth -> Modifier.clearAndSetSemantics {
                            contentDescription = label
                            role = Role.Button
                            onClick { onOpenHearth(); true }
                        }
                        is Leading.Notice -> Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                    },
                ),
        ) {
            AnimatedContent(
                targetState = current,
                contentKey = { if (it is Leading.Notice) it.visuals else it },
                transitionSpec = {
                    (fadeIn(motion.defaultEffectsSpec()) + scaleIn(motion.fastSpatialSpec(), initialScale = 0.85f)) togetherWith
                        fadeOut(motion.fastEffectsSpec()) using
                        SizeTransform(clip = false) { _, _ -> motion.defaultSpatialSpec() }
                },
                contentAlignment = Alignment.CenterStart,
                label = "leading",
            ) { held ->
                when (held) {
                    Leading.Hearth -> HearthContent(hearth)
                    is Leading.Notice -> NoticeContent(held.visuals)
                }
            }
        }
    }
}

/** A notice on its own capsule: in review it drops in at the top center. */
@Composable
fun NoticePill(notice: SnackbarVisuals, modifier: Modifier = Modifier) {
    Surface(
        shape = CircleShape,
        color = PillColor,
        contentColor = Color.White,
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        NoticeContent(notice)
    }
}

/** A notice's glyph, tinted by its tone, then its words (at most two lines). */
@Composable
private fun NoticeContent(notice: SnackbarVisuals) {
    val tone = (notice as? CameraNotice)?.tone ?: CameraNotice.Tone.Done
    val (icon, tint) = when (tone) {
        CameraNotice.Tone.Sending -> Icons.AutoMirrored.Rounded.Send to Color.White
        CameraNotice.Tone.Done -> Icons.Rounded.CheckCircle to Color.White
        CameraNotice.Tone.Problem -> Icons.Rounded.ErrorOutline to MaterialTheme.colorScheme.error
    }
    val fontSize = with(LocalDensity.current) { 15.dp.toSp() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .padding(start = 14.dp, end = 18.dp, top = 8.dp, bottom = 8.dp),
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(
            notice.message,
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelLargeEmphasized,
        )
    }
}

/** The hearth's stacked faces (or a violet dot) and "3 new". */
@Composable
private fun HearthContent(hearth: Hearth) {
    // Fixed type size: camera chrome stays clamped so it never covers the viewfinder.
    val fontSize = with(LocalDensity.current) { 15.dp.toSp() }
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .heightIn(min = 48.dp)
            .padding(start = 8.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
    ) {
        if (hearth.faces.isNotEmpty()) {
            Box(Modifier.width(HearthFaceSize + (HearthFaceSize - HearthOverlap) * (hearth.faces.size - 1) + 4.dp)) {
                hearth.faces.forEachIndexed { index, face ->
                    Avatar(
                        name = face.name,
                        id = face.id,
                        imageUrl = face.imageUrl,
                        size = HearthFaceSize,
                        modifier = Modifier
                            .offset(x = (HearthFaceSize - HearthOverlap) * index)
                            .border(1.5.dp, WhispTheme.brand.signal, CircleShape),
                    )
                }
            }
            Box(Modifier.width(8.dp))
        } else {
            Box(
                Modifier
                    .padding(start = 6.dp, end = 8.dp)
                    .size(10.dp)
                    .border(5.dp, WhispTheme.brand.signal, CircleShape),
            )
        }
        Text(
            pluralStringResource(R.plurals.camera_hearth_count, hearth.count, hearth.count),
            fontSize = fontSize,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
        )
    }
}

/** The quick zoom stops as a connected toggle group: 0.5 (with an ultra wide), 1x, 2. */
@Composable
fun ZoomControl(zoom: ZoomState, onZoom: (Float) -> Unit, modifier: Modifier = Modifier) {
    val stops = zoom.stops
    if (stops.size < 2) return
    val selected = zoom.selectedStop
    Row(
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween),
        modifier = modifier,
    ) {
        stops.forEachIndexed { index, stop ->
            val checked = stop == selected
            val label = formatZoom(stop, checked)
            ToggleButton(
                checked = checked,
                onCheckedChange = { onZoom(stop) },
                shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    stops.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                colors = ToggleButtonDefaults.colors(
                    containerColor = Color.Black.copy(alpha = 0.35f),
                    contentColor = Color.White,
                    checkedContainerColor = Color.White.copy(alpha = 0.9f),
                    checkedContentColor = Color.Black,
                ),
                modifier = Modifier
                    .heightIn(min = 40.dp)
                    .clearAndSetSemantics {
                        contentDescription = labelFor(stop)
                        role = Role.RadioButton
                        onClick { onZoom(stop); true }
                    },
            ) {
                Text(label, style = MaterialTheme.typography.labelLargeEmphasized)
            }
        }
    }
}

private fun formatZoom(stop: Float, selected: Boolean): String {
    val number = if (stop % 1f == 0f) stop.toInt().toString() else NumberFormat.getInstance().format(stop.toDouble())
    return if (selected) "${number}x" else number
}

private fun labelFor(stop: Float): String = formatZoom(stop, selected = true)

/** "0:12" on a record-red capsule (white digits, 5.4:1), over a wavy progress line. */
@Composable
fun RecordingIndicator(progress: () -> Float, maxMs: Long, modifier: Modifier = Modifier) {
    // The bar reads progress as it draws; the timer recomposes once a second.
    val seconds by remember(maxMs) { derivedStateOf { (progress() * maxMs / 1000).toInt() } }
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = modifier) {
        LinearWavyProgressIndicator(
            progress = progress,
            color = Color(0xFFFF453A),
            trackColor = Color.White.copy(alpha = 0.3f),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )
        Surface(
            color = RecordRed,
            contentColor = Color.White,
            shape = CircleShape,
            modifier = Modifier.padding(top = 12.dp),
        ) {
            Text(
                "%d:%02d".format(seconds / 60, seconds % 60),
                style = MaterialTheme.typography.labelLargeEmphasized.copy(fontFeatureSettings = "tnum"),
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
    }
}

/** "To maya" above the shutter: the next capture is addressed. Tap clears it. */
@Composable
fun TargetChip(target: SendTarget, onClear: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    val clearLabel = stringResource(R.string.camera_clear_target)
    Surface(
        onClick = onClear,
        enabled = enabled,
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.45f),
        contentColor = Color.White,
        modifier = modifier.heightIn(min = 40.dp),
        border = androidx.compose.foundation.BorderStroke(1.5.dp, WhispTheme.brand.signalLight),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(start = 6.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
        ) {
            when (target) {
                is SendTarget.Friend -> whisp.chat.ui.components.Avatar(target.name, target.id, target.imageUrl, size = 28.dp, shape = CircleShape)
                is SendTarget.Group -> whisp.chat.ui.components.GroupAvatar(target.name, emptyList(), size = 28.dp)
            }
            Text(
                stringResource(R.string.camera_sending_to, target.name),
                modifier = Modifier.weight(1f, fill = false).padding(start = 8.dp),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.labelLargeEmphasized,
            )
            Icon(
                Icons.Rounded.Close,
                contentDescription = clearLabel,
                modifier = Modifier
                    .padding(start = 6.dp)
                    .size(18.dp),
            )
        }
    }
}

/** The record capsule's red: white digits on it read at 5.4:1. */
private val RecordRed = Color(0xFFD70015)

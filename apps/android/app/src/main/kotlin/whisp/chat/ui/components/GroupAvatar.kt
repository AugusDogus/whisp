package whisp.chat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import whisp.chat.core.GroupMemberAvatar
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * How far the enclosing [EmberAvatar] has turned its shape, in degrees. A group's
 * faces ride their leaves round with the clover and stay upright.
 */
internal val LocalFaceTurn = compositionLocalOf<() -> Float> { { 0f } }

/** Below this a clover has no room for faces: it shows the group glyph. */
private val MinFacesSize = 36.dp

/**
 * A group's mark: a clover whose four leaves each hold a member's face (Clover4Leaf
 * has its lobes on the diagonals). Three members fill three leaves; a fourth leaf
 * says "+N" when more people are in the group. Two sit on one diagonal; one fills
 * the clover. Decorative: callers describe the group in text.
 */
@Composable
fun GroupAvatar(
    name: String,
    members: List<GroupMemberAvatar>,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
    /** Members beyond [members] (the group's count minus the faces it has). */
    more: Int = 0,
    /** False inside an [EmberAvatar], which clips (and turns) the clover itself. */
    clipped: Boolean = true,
) {
    val scheme = MaterialTheme.colorScheme
    // A stable order (known faces first, then by id), so the clover never reshuffles
    // when the core lists members in a different order after a refresh.
    val shown = members
        .sortedWith(compareBy<GroupMemberAvatar>({ it.name == null }, { it.userId }))
        .take(if (more > 0 || members.size > 4) 3 else 4)
    val extra = more + (members.size - shown.size)
    Box(
        modifier = modifier
            .size(size)
            .then(if (clipped) Modifier.clip(MaterialShapes.Clover4Leaf.toShape()) else Modifier)
            .background(scheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        when {
            shown.isEmpty() || size < MinFacesSize -> Icon(
                Icons.Rounded.Group,
                contentDescription = null,
                tint = scheme.onSecondaryContainer,
                modifier = Modifier.size(size * 0.5f),
            )
            shown.size == 1 -> Face(shown.single(), size * 0.72f, angle = null)
            else -> {
                val face = size * 0.4f
                // Leaves clockwise from the upper left; two faces take one diagonal.
                val leaves = if (shown.size == 2) listOf(225f, 45f) else listOf(225f, 315f, 45f, 135f)
                shown.forEachIndexed { index, member -> Face(member, face, angle = leaves[index], radius = size * 0.3f) }
                if (extra > 0 && shown.size == 3) {
                    Leaf(angle = leaves[3], radius = size * 0.3f) {
                        val fontSize = with(LocalDensity.current) { (face * 0.42f).toSp() }
                        Box(
                            Modifier
                                .size(face)
                                .background(scheme.surfaceContainerHighest, CircleShape),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                "+${extra.coerceAtMost(99)}",
                                color = scheme.onSurfaceVariant,
                                fontSize = fontSize,
                                lineHeight = fontSize,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Face(member: GroupMemberAvatar, size: Dp, angle: Float?, radius: Dp = 0.dp) {
    Leaf(angle, radius) {
        // Unknown members (not your friends) get Avatar's person glyph.
        Avatar(name = member.name.orEmpty(), id = member.userId, imageUrl = member.imageUrl, size = size)
    }
}

/** Places [content] in the leaf at [angle] (degrees, 0 = right), turning with the clover and staying upright. */
@Composable
private fun Leaf(angle: Float?, radius: Dp, content: @Composable () -> Unit) {
    val turn = LocalFaceTurn.current
    Box(
        Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    val (x, y) = if (angle == null) {
                        0 to 0
                    } else {
                        val radians = Math.toRadians((angle + turn()).toDouble())
                        val r = radius.toPx()
                        (cos(radians) * r).roundToInt() to (sin(radians) * r).roundToInt()
                    }
                    placeable.place(x, y)
                }
            },
    ) { content() }
}

/** People in [this] group beyond the faces it carries. */
val whisp.chat.core.GroupSummary.moreMembers: Int
    get() = (memberCount.toInt() - memberAvatars.size).coerceAtLeast(0)

/** A group's clover in an [EmberAvatar]: it turns and glows while whisps wait, its faces riding the leaves. */
@Composable
fun GroupEmberAvatar(
    name: String,
    members: List<GroupMemberAvatar>,
    ring: AvatarRing,
    size: Dp,
    modifier: Modifier = Modifier,
    more: Int = 0,
    showCount: Boolean = false,
    settle: Float = 0f,
) {
    EmberAvatar(
        ring = ring,
        size = size,
        modifier = modifier,
        showCount = showCount,
        restShape = MaterialShapes.Clover4Leaf,
        unreadShape = MaterialShapes.Clover4Leaf,
        settle = settle,
        faceTurns = true,
    ) {
        GroupAvatar(name, members, size = size, more = more, clipped = false)
    }
}

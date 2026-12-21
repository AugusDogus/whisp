package whisp.chat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Group
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.center
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import whisp.chat.core.GroupMemberAvatar

/** Two faces on a diagonal, leaving the upper end free for the unread count. */
@Composable
fun GroupAvatar(
    members: List<GroupMemberAvatar>,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
) {
    val scheme = MaterialTheme.colorScheme
    if (members.isEmpty() || size < 36.dp) {
        Box(modifier.size(size).background(scheme.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.Group, null, Modifier.size(size * 0.5f), tint = scheme.onSecondaryContainer)
        }
        return
    }

    // Prefer known members and keep the same pair and order across refreshes.
    val shown = remember(members) {
        members.sortedWith(compareBy<GroupMemberAvatar>({ it.name == null }, { it.userId })).take(2)
    }
    Box(modifier.size(size), contentAlignment = Alignment.Center) {
        val back = shown.first()
        if (shown.size == 1) {
            Avatar(back.name.orEmpty(), back.userId, back.imageUrl, size = size)
        } else {
            val front = shown.last()
            val face = size * 0.65f
            val offset = (size - face) / 2
            Avatar(
                back.name.orEmpty(), back.userId, back.imageUrl, size = face,
                modifier = Modifier.offset(-offset, -offset).drawWithCache {
                    // Reveal the actual surface between faces, including selection tints.
                    val delta = offset.toPx() * 2
                    val center = this.size.center + Offset(if (layoutDirection == LayoutDirection.Ltr) delta else -delta, delta)
                    val cutout = Path().apply { addOval(Rect(center, face.toPx() / 2 + 2.dp.toPx())) }
                    onDrawWithContent { clipPath(cutout, ClipOp.Difference) { this@onDrawWithContent.drawContent() } }
                },
            )
            Avatar(front.name.orEmpty(), front.userId, front.imageUrl, size = face, modifier = Modifier.offset(offset, offset))
        }
    }
}

/** Keep the faces still as the unread gradient turns around them. */
@Composable
fun GroupEmberAvatar(
    members: List<GroupMemberAvatar>,
    ring: AvatarRing,
    size: Dp,
    modifier: Modifier = Modifier,
    showCount: Boolean = false,
    settle: Float = 0f,
) {
    EmberAvatar(
        ring = ring,
        size = size,
        modifier = modifier,
        showCount = showCount,
        unreadShape = MaterialShapes.Circle,
        settle = settle,
    ) {
        GroupAvatar(members, size = size * 0.86f)
    }
}

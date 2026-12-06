package whisp.chat.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.toShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import whisp.chat.core.GroupMemberAvatar

/**
 * Up to three member pictures overlapping on a soft clover, the group's mark.
 * Decorative: callers describe the group in text.
 */
@Composable
fun GroupAvatar(
    name: String,
    members: List<GroupMemberAvatar>,
    modifier: Modifier = Modifier,
    size: Dp = 48.dp,
) {
    val shown = members.take(3)
    Box(
        modifier = modifier
            .size(size)
            .clip(MaterialShapes.Clover4Leaf.toShape())
            .background(MaterialTheme.colorScheme.secondaryContainer),
        contentAlignment = Alignment.Center,
    ) {
        if (shown.isEmpty()) {
            Text(
                text = name.trim().firstOrNull()?.uppercase() ?: "#",
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                fontWeight = FontWeight.SemiBold,
                fontSize = (size.value * 0.4f).sp,
            )
        } else {
            val small = size * 0.52f
            val offsets = when (shown.size) {
                1 -> listOf(0.dp to 0.dp)
                2 -> listOf(-size * 0.14f to -size * 0.1f, size * 0.14f to size * 0.1f)
                else -> listOf(0.dp to -size * 0.16f, -size * 0.16f to size * 0.14f, size * 0.16f to size * 0.14f)
            }
            shown.forEachIndexed { index, member ->
                val (x, y) = offsets[index]
                Avatar(
                    // Unknown members (not your friends) fall back to Avatar's "?".
                    name = member.name.orEmpty(),
                    id = member.userId,
                    imageUrl = member.imageUrl,
                    size = if (shown.size == 1) size * 0.7f else small,
                    shape = CircleShape,
                    modifier = Modifier
                        .offset(x, y)
                        .border(1.5.dp, MaterialTheme.colorScheme.secondaryContainer, CircleShape),
                )
            }
        }
    }
}

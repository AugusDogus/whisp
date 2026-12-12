package whisp.chat.ui.app

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.navigation3.ui.LocalNavAnimatedContentScope
import whisp.chat.ui.theme.LocalReduceMotion

/** The signed-in graph's shared-transition scope; null outside it (previews, tests). */
val LocalSharedTransitionScope = compositionLocalOf<SharedTransitionScope?> { null }

/**
 * Marks a face that flies between screens: a rail or row avatar and the viewer
 * header share [key] ("avatar-rail-<id>"). A no-op outside the navigation graph,
 * without a key, and with animations off (the screens crossfade instead).
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun Modifier.sharedAvatar(key: String?): Modifier {
    val scope = LocalSharedTransitionScope.current ?: return this
    if (key == null || LocalReduceMotion.current) return this
    val animated = LocalNavAnimatedContentScope.current
    return with(scope) {
        this@sharedAvatar.sharedElement(rememberSharedContentState("avatar-$key"), animated)
    }
}

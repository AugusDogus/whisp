package whisp.chat.feature.friends

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember

/**
 * Keeps a newest-first list at its start when a newer item arrives. Lazy lists hold on
 * to the first visible key, which would leave the new item outside the viewport.
 * Someone who has scrolled away, even within the first item, keeps their place.
 */
@Composable
internal fun KeepNewestInView(list: LazyListState, newestKey: String?) {
    val seen = remember(list) { SeenKey(newestKey) }
    // A side effect runs before the next measure, which is what would move the list to the old key.
    SideEffect {
        val previous = seen.key
        seen.key = newestKey
        if (previous == null || newestKey == null || previous == newestKey) return@SideEffect
        val atStart = list.firstVisibleItemIndex == 0 && list.firstVisibleItemScrollOffset == 0
        if (atStart && !list.isScrollInProgress) list.requestScrollToItem(0)
    }
}

private class SeenKey(var key: String?)

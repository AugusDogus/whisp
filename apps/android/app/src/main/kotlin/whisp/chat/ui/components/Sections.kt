package whisp.chat.ui.components

import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/**
 * A section title inside a lazy list of segmented items. Neutral on purpose:
 * ember is for what waits, so headings never compete with an unread row.
 */
fun LazyListScope.sectionHeader(key: String, title: String) {
    item(key = "section-$key", contentType = "section") {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmallEmphasized,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier
                .padding(start = 8.dp, top = 20.dp, bottom = 8.dp)
                .semantics { heading() }
                .animateItem(),
        )
    }
}

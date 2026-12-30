package whisp.chat.feature.camera

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.dp
import whisp.chat.R

@Composable
internal fun AutoSaveDialog(onEnable: () -> Unit, onDismiss: () -> Unit, onSettings: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.PhotoLibrary, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
        title = { Text(stringResource(R.string.auto_save_title)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.auto_save_question))
                val settings = stringResource(R.string.auto_save_settings)
                val note = stringResource(R.string.auto_save_once, settings)
                val style = SpanStyle(color = MaterialTheme.colorScheme.primary, textDecoration = TextDecoration.Underline)
                Text(buildAnnotatedString {
                    append(note.substringBefore(settings))
                    withLink(LinkAnnotation.Clickable("settings", TextLinkStyles(style)) { onSettings() }) {
                        append(settings)
                    }
                    append(note.substringAfter(settings))
                })
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.auto_save_no)) } },
        confirmButton = {
            Button(onClick = onEnable, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.auto_save_yes)) }
        },
    )
}

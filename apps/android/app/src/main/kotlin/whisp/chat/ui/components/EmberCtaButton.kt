package whisp.chat.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import whisp.chat.ui.theme.WhispTheme

/**
 * The one filled ember action on a screen (send to a group, send to a friend):
 * [WhispBrand.emberCta] with a white bold label at 56dp, the only pairing of white
 * on ember that reads (4.29:1, large text). Full width by default.
 */
@Composable
fun EmberCtaButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    enabled: Boolean = true,
) {
    val height = ButtonDefaults.MediumContainerHeight
    val haptics = rememberWhispHaptics()
    Button(
        onClick = {
            haptics.confirm()
            onClick()
        },
        enabled = enabled,
        shapes = ButtonDefaults.shapesFor(height),
        colors = ButtonDefaults.buttonColors(containerColor = WhispTheme.brand.emberCta, contentColor = Color.White),
        contentPadding = ButtonDefaults.contentPaddingFor(height),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = height),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, modifier = Modifier.size(ButtonDefaults.iconSizeFor(height)))
        Text(
            label,
            style = ButtonDefaults.textStyleFor(height),
            fontWeight = FontWeight.Bold,
            modifier = Modifier.padding(start = if (icon != null) ButtonDefaults.iconSpacingFor(height) else 0.dp),
        )
    }
}

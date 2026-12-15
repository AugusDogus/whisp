package whisp.chat.feature.camera

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.CropSquare
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Highlight
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import whisp.chat.R

private enum class DrawingPanel { Tools, Colors }

@Composable
internal fun BoxScope.MarkupControls(
    markup: Markup,
    brush: InkBrush,
    erasing: Boolean,
    onBrush: (InkBrush) -> Unit,
    onErase: () -> Unit,
    onChange: (Markup) -> Unit,
    onDone: () -> Unit,
) {
    var panel by remember { mutableStateOf<DrawingPanel?>(null) }
    BackHandler(enabled = panel != null) { panel = null }
    fun choose(next: InkBrush) {
        onBrush(next)
        panel = null
    }

    val buttons: @Composable (Boolean) -> Unit = { arc ->
        IconButton(onClick = { onChange(markup.undo()) }, enabled = markup.canUndo) {
            Icon(Icons.AutoMirrored.Rounded.Undo, stringResource(R.string.markup_undo))
        }
        IconButton(onClick = { onChange(markup.redo()) }, enabled = markup.canRedo) {
            Icon(Icons.AutoMirrored.Rounded.Redo, stringResource(R.string.markup_redo))
        }
        ToolButton(panel == DrawingPanel.Tools, {
            panel = if (panel == DrawingPanel.Tools) null else DrawingPanel.Tools
        }) {
            BrushIcon(brush.tool.takeUnless { erasing && !arc }, brush.width)
        }
        ToolButton(panel == DrawingPanel.Colors, {
            panel = if (panel == DrawingPanel.Colors) null else DrawingPanel.Colors
        }) {
            val color = stringResource(Palette.first { it.first == brush.color }.second)
            val label = stringResource(R.string.markup_color, color)
            Box(
                Modifier.size(24.dp).background(brush.color, CircleShape)
                    .border(1.dp, LocalContentColor.current.copy(alpha = 0.65f), CircleShape)
                    .semantics { contentDescription = label },
            )
        }
    }
    BoxWithConstraints(
        Modifier.align(Alignment.BottomCenter)
            .padding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom).asPaddingValues())
            .padding(horizontal = 8.dp),
    ) {
        val arc = LocalReviewLayout.current == ReviewLayout.Arc && maxWidth < 588.dp
        Column(
            modifier = Modifier.padding(vertical = if (arc) 0.dp else 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (panel != null) {
                Surface(shape = MaterialTheme.shapes.extraLarge, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                    Column(Modifier.padding(4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        when (panel) {
                            DrawingPanel.Tools -> {
                                Row(Modifier.horizontalScroll(rememberScrollState())) {
                                    InkTool.entries.forEach { tool ->
                                        ToolButton(!erasing && brush.tool == tool, { choose(brush.copy(tool = tool)) }) {
                                            BrushIcon(tool)
                                        }
                                    }
                                    if (!arc) ToolButton(erasing, { onErase(); panel = null }) { BrushIcon(null) }
                                }
                                Row {
                                    InkWidth.entries.forEach { width ->
                                        ToolButton(!erasing && brush.width == width, { choose(brush.copy(width = width)) }) {
                                            WidthSample(width)
                                        }
                                    }
                                }
                            }
                            DrawingPanel.Colors -> InkColors(brush.color) { choose(brush.copy(color = it)) }
                            null -> Unit
                        }
                    }
                }
            }
            if (arc) {
                EditorArc(doneLabel = stringResource(R.string.action_done), onDone = onDone) {
                    buttons(true)
                    ToolButton(erasing, {
                        if (erasing) choose(brush) else onErase()
                        panel = null
                    }) { BrushIcon(null) }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.weight(1f, fill = false),
                        shadowElevation = 4.dp,
                    ) {
                        Row(Modifier.padding(4.dp).horizontalScroll(rememberScrollState())) { buttons(false) }
                    }
                    Button(onClick = onDone, shapes = ButtonDefaults.shapes()) { Text(stringResource(R.string.action_done)) }
                }
            }
        }
    }
}

@Composable
private fun BrushIcon(tool: InkTool?, currentWidth: InkWidth? = null) {
    val (icon, name) = when (tool) {
        InkTool.Pen -> Icons.Rounded.Draw to R.string.markup_pen
        InkTool.Highlighter -> Icons.Rounded.Highlight to R.string.markup_highlighter
        InkTool.Arrow -> Icons.Rounded.NorthEast to R.string.markup_arrow
        InkTool.Rectangle -> Icons.Rounded.CropSquare to R.string.markup_rectangle
        InkTool.Ellipse -> Icons.Rounded.RadioButtonUnchecked to R.string.markup_ellipse
        null -> null to R.string.markup_eraser
    }
    val label = when {
        currentWidth == null -> stringResource(name)
        tool == null -> stringResource(R.string.markup_tool, stringResource(name))
        else -> stringResource(R.string.markup_brush, stringResource(name), stringResource(currentWidth.label))
    }
    if (icon != null) Icon(icon, label) else Icon(painterResource(R.drawable.ic_erase_stroke), label)
}

@Composable
internal fun InkColors(selectedColor: Color, onChoose: (Color) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState())) {
        Palette.forEach { (color, name) ->
            val label = stringResource(name)
            val active = selectedColor == color
            IconButton(
                onClick = { onChoose(color) },
                modifier = Modifier.semantics { contentDescription = label; selected = active },
            ) {
                val outline = if (active) Modifier.border(2.dp, LocalContentColor.current, CircleShape) else Modifier
                Box(outline.padding(4.dp).size(24.dp).background(color, CircleShape))
            }
        }
    }
}

@Composable
internal fun ToolButton(checked: Boolean, onClick: () -> Unit, icon: @Composable () -> Unit) {
    IconToggleButton(
        checked = checked,
        onCheckedChange = { onClick() },
        colors = IconButtonDefaults.filledTonalIconToggleButtonColors(
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onSurface,
            checkedContainerColor = MaterialTheme.colorScheme.primary,
            checkedContentColor = MaterialTheme.colorScheme.onPrimary,
        ),
        shapes = IconButtonDefaults.toggleableShapes(),
    ) { icon() }
}

private val InkWidth.label: Int
    get() = when (this) {
        InkWidth.Thin -> R.string.markup_thin
        InkWidth.Medium -> R.string.markup_medium
        InkWidth.Thick -> R.string.markup_thick
    }

@Composable
private fun WidthSample(width: InkWidth) {
    val color = LocalContentColor.current
    val label = stringResource(R.string.markup_width, stringResource(width.label))
    Canvas(Modifier.size(24.dp).semantics { contentDescription = label }) {
        drawLine(
            color, Offset(4.dp.toPx(), center.y), Offset(size.width - 4.dp.toPx(), center.y),
            width.units.dp.toPx(), StrokeCap.Round,
        )
    }
}

private val Palette = listOf(
    Color.White to R.string.markup_white, Color.Black to R.string.markup_black,
    Color(0xFFFF453A) to R.string.markup_red, Color(0xFFFF9F0A) to R.string.markup_orange,
    Color(0xFFFFD60A) to R.string.markup_yellow, Color(0xFF30D158) to R.string.markup_green,
    Color(0xFF0A84FF) to R.string.markup_blue, Color(0xFFBF5AF2) to R.string.markup_purple,
)

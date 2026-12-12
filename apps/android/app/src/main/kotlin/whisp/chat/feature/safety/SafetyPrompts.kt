package whisp.chat.feature.safety

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Flag
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuGroup
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.DropdownMenuPopup
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.LoadingIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.SegmentedListItem
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import whisp.chat.R
import whisp.chat.core.ReportReason
import whisp.chat.data.message
import whisp.chat.ui.components.ConfirmDialog

/** Hosts whichever block or report prompt [viewModel] has open, and reports results. */
@Composable
fun SafetyPrompts(viewModel: UserSafetyViewModel, onMessage: suspend (SafetyMessage) -> Unit) {
    val prompt by viewModel.prompt.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.messages.collect(onMessage) }
    when (val current = prompt) {
        is SafetyPrompt.ConfirmBlock -> ConfirmDialog(
            icon = Icons.Rounded.Block,
            title = stringResource(R.string.safety_block_title, current.user.name),
            body = current.error?.message() ?: stringResource(R.string.safety_block_body),
            confirmLabel = stringResource(if (current.working) R.string.safety_blocking else R.string.safety_block),
            confirmEnabled = !current.working,
            onConfirm = viewModel::confirmBlock,
            onDismiss = viewModel::dismiss,
        )
        is SafetyPrompt.Report -> ReportSheet(
            report = current,
            onReason = viewModel::setReason,
            onDetails = viewModel::setDetails,
            onSubmit = viewModel::submitReport,
            onDismiss = viewModel::dismiss,
        )
        null -> Unit
    }
}

/**
 * A "More options" button with Report and Block for [user], like Expo's
 * `SafetyMenu` on viewer, friend request, search result, and group member rows.
 * The prompts open through [viewModel]; the screen hosts [SafetyPrompts].
 */
@Composable
fun SafetyMenuButton(user: SafetyUser, viewModel: UserSafetyViewModel, modifier: Modifier = Modifier, tint: Color = Color.Unspecified) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier) {
        IconButton(onClick = { expanded = true }) {
            Icon(
                Icons.Rounded.MoreVert,
                contentDescription = stringResource(R.string.safety_more_options, user.name),
                tint = if (tint == Color.Unspecified) MaterialTheme.colorScheme.onSurfaceVariant else tint,
            )
        }
        // Expressive grouped menu: reporting first, blocking set apart in error.
        DropdownMenuPopup(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 0, count = 2)) {
                DropdownMenuItem(
                    onClick = {
                        expanded = false
                        viewModel.requestReport(user)
                    },
                    text = { Text(stringResource(R.string.report_action)) },
                    shape = MenuDefaults.standaloneItemShape,
                    leadingIcon = { Icon(Icons.Rounded.Flag, contentDescription = null) },
                )
            }
            Spacer(Modifier.height(MenuDefaults.GroupSpacing))
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(index = 1, count = 2)) {
                DropdownMenuItem(
                    onClick = {
                        expanded = false
                        viewModel.requestBlock(user)
                    },
                    text = { Text(stringResource(R.string.safety_block), color = MaterialTheme.colorScheme.error) },
                    shape = MenuDefaults.standaloneItemShape,
                    leadingIcon = { Icon(Icons.Rounded.Block, contentDescription = null, tint = MaterialTheme.colorScheme.error) },
                )
            }
        }
    }
}

@Composable
fun ReportReason.label(): String = stringResource(
    when (this) {
        ReportReason.SPAM -> R.string.report_spam
        ReportReason.HARASSMENT -> R.string.report_harassment
        ReportReason.SEXUAL_CONTENT -> R.string.report_sexual
        ReportReason.CHILD_SAFETY -> R.string.report_child_safety
        ReportReason.VIOLENCE -> R.string.report_violence
        ReportReason.OTHER -> R.string.report_other
    },
)

@Composable
fun ReportSheet(
    report: SafetyPrompt.Report,
    onReason: (ReportReason) -> Unit,
    onDetails: (String) -> Unit,
    onSubmit: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        ReportForm(report, onReason, onDetails, onSubmit)
    }
}

@Composable
fun ReportForm(
    report: SafetyPrompt.Report,
    onReason: (ReportReason) -> Unit,
    onDetails: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    Column(
        modifier = Modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp)
            .navigationBarsPadding()
            .imePadding(),
        verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap),
    ) {
        Icon(
            Icons.Rounded.Flag,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.error,
            modifier = Modifier
                .padding(horizontal = 8.dp)
                .size(28.dp),
        )
        Text(
            stringResource(R.string.report_title, report.user.name),
            style = MaterialTheme.typography.headlineSmallEmphasized,
            modifier = Modifier
                .padding(horizontal = 8.dp, vertical = 8.dp)
                .semantics { heading() },
        )
        Text(
            stringResource(R.string.report_prompt),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 4.dp),
        )
        Text(
            stringResource(R.string.report_body),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 8.dp, end = 8.dp, bottom = 12.dp),
        )
        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(ListItemDefaults.SegmentedGap)) {
            val reasons = ReportReason.entries
            reasons.forEachIndexed { index, reason ->
                val selected = report.reason == reason
                SegmentedListItem(
                    shapes = ListItemDefaults.segmentedShapes(index = index, count = reasons.size),
                    colors = ListItemDefaults.segmentedColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHighest),
                    trailingContent = { RadioButton(selected = selected, onClick = null) },
                    modifier = Modifier.selectable(
                        selected = selected,
                        enabled = !report.submitting,
                        role = Role.RadioButton,
                        onClick = { onReason(reason) },
                    ),
                ) { Text(reason.label()) }
            }
        }
        OutlinedTextField(
            value = report.details,
            onValueChange = onDetails,
            enabled = !report.submitting,
            label = { Text(stringResource(R.string.report_details)) },
            placeholder = { Text(stringResource(R.string.report_details_hint)) },
            supportingText = { Text("${report.details.length} / 2000") },
            minLines = 3,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp),
        )
        report.problem?.let { problem ->
            Text(
                when (problem) {
                    ReportProblem.DailyLimit -> stringResource(R.string.report_daily_limit)
                    is ReportProblem.Failed -> problem.error.message()
                },
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .padding(horizontal = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        val height = ButtonDefaults.MediumContainerHeight
        Button(
            onClick = onSubmit,
            enabled = report.reason != null && !report.submitting,
            shapes = ButtonDefaults.shapesFor(height),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.error,
                contentColor = MaterialTheme.colorScheme.onError,
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp)
                .height(height),
        ) {
            if (report.submitting) {
                LoadingIndicator(color = MaterialTheme.colorScheme.onError, modifier = Modifier.size(32.dp))
            } else {
                Text(stringResource(R.string.report_submit), style = ButtonDefaults.textStyleFor(height))
            }
        }
    }
}

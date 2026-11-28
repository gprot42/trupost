package io.github.gprot42.trupost.core.designsystem.component

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp

/** One choice in a [PickerDialog]. */
data class PickerOption(val key: String, val title: String, val icon: ImageVector? = null, val subtitle: String? = null)

/** A short scrolling list to pick one thing from ("Move to…"). Picking closes it. */
@Composable
fun PickerDialog(title: String, options: List<PickerOption>, cancelLabel: String, onPick: (PickerOption) -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                options.forEach { option ->
                    ListRow(
                        title = option.title,
                        subtitle = option.subtitle,
                        leading = option.icon?.let { icon -> { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) } },
                        onClick = { onPick(option) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(cancelLabel) } },
    )
}

/** Tick any number of options on or off (Gmail's "Label as…"). Changes apply as you tick. */
@Composable
fun CheckListDialog(
    title: String,
    options: List<PickerOption>,
    checked: Set<String>,
    doneLabel: String,
    onToggle: (PickerOption, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                options.forEach { option ->
                    val on = option.key in checked
                    ListRow(
                        title = option.title,
                        leading = { Box { Checkbox(checked = on, onCheckedChange = null) } },
                        onClick = { onToggle(option, !on) },
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text(doneLabel) } },
    )
}

/** A yes/no question with an explanation. Dismissing counts as no. */
@Composable
fun ConfirmDialog(title: String, body: String, confirmLabel: String, cancelLabel: String, onResult: (Boolean) -> Unit) {
    AlertDialog(
        onDismissRequest = { onResult(false) },
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = { TextButton(onClick = { onResult(true) }) { Text(confirmLabel) } },
        dismissButton = { TextButton(onClick = { onResult(false) }) { Text(cancelLabel) } },
    )
}

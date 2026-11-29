package io.github.gprot42.trupost.feature.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.gprot42.trupost.core.data.MessageButton
import io.github.gprot42.trupost.core.designsystem.theme.Space

/** "Buttons under a message": shows the order, and a dialog to move each button up or down. */
@Composable
internal fun MessageButtonsRow(order: List<MessageButton>, onChange: (List<MessageButton>) -> Unit) {
    var arranging by remember { mutableStateOf(false) }
    val names = order.map { stringResource(it.label()) }
    SettingRow(
        title = stringResource(R.string.settings_message_buttons),
        subtitle = names.joinToString(" · "),
        onClick = { arranging = true },
    )
    if (arranging) ArrangeDialog(order, onDone = { onChange(it); arranging = false }, onDismiss = { arranging = false })
}

@Composable
private fun ArrangeDialog(start: List<MessageButton>, onDone: (List<MessageButton>) -> Unit, onDismiss: () -> Unit) {
    var order by remember { mutableStateOf(start) }
    fun move(from: Int, to: Int) {
        order = order.toMutableList().apply { add(to, removeAt(from)) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_message_buttons)) },
        text = {
            Column {
                Text(stringResource(R.string.settings_message_buttons_help), style = MaterialTheme.typography.bodyMedium)
                order.forEachIndexed { i, button ->
                    val name = stringResource(button.label())
                    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = Space.xs), verticalAlignment = Alignment.CenterVertically) {
                        Text("${i + 1}. $name", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                        IconButton(onClick = { move(i, i - 1) }, enabled = i > 0) {
                            Icon(Icons.Filled.KeyboardArrowUp, stringResource(R.string.settings_move_earlier, name))
                        }
                        IconButton(onClick = { move(i, i + 1) }, enabled = i < order.lastIndex) {
                            Icon(Icons.Filled.KeyboardArrowDown, stringResource(R.string.settings_move_later, name))
                        }
                    }
                }
                TextButton(onClick = { order = MessageButton.DEFAULT_ORDER }) { Text(stringResource(R.string.settings_message_buttons_reset)) }
            }
        },
        confirmButton = { TextButton(onClick = { onDone(order) }) { Text(stringResource(R.string.settings_message_buttons_done)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.settings_cancel)) } },
    )
}

private fun MessageButton.label() = when (this) {
    MessageButton.DELETE -> R.string.settings_button_delete
    MessageButton.REPLY -> R.string.settings_button_reply
    MessageButton.FORWARD -> R.string.settings_button_forward
    MessageButton.ARCHIVE -> R.string.settings_button_archive
}

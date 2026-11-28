package io.github.gprot42.trupost.core.designsystem.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimePicker
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.Space
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** One preset, e.g. "Tomorrow" at 08:00 → [atMillis]. */
data class TimeOption(val label: String, val atMillis: Long)

/**
 * "When?" sheet shared by snooze and send-later: the presets that make sense right now,
 * then "Pick date & time". Custom times in the past are rejected.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TimeChoiceSheet(
    title: String,
    options: List<TimeOption>,
    customLabel: String,
    confirmLabel: String,
    cancelLabel: String,
    onPick: (Long) -> Unit,
    onDismiss: () -> Unit,
) {
    var custom by remember { mutableStateOf(false) }
    val context = LocalContext.current
    if (!custom) {
        ModalBottomSheet(onDismissRequest = onDismiss) {
            Column(Modifier.padding(bottom = Space.xl)) {
                Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(horizontal = Space.gutter, vertical = Space.s))
                options.forEach { o ->
                    ListRow(
                        title = o.label,
                        trailing = {
                            Text(
                                android.text.format.DateUtils.formatDateTime(
                                    context, o.atMillis,
                                    android.text.format.DateUtils.FORMAT_SHOW_WEEKDAY or android.text.format.DateUtils.FORMAT_ABBREV_WEEKDAY or
                                        android.text.format.DateUtils.FORMAT_SHOW_TIME,
                                ),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        },
                        onClick = { onPick(o.atMillis) },
                    )
                }
                ListRow(title = customLabel, leading = { Icon(MailIcons.Clock, null) }, onClick = { custom = true })
            }
        }
    } else {
        CustomDateTime(confirmLabel, cancelLabel, onPick = onPick, onDismiss = onDismiss)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CustomDateTime(confirmLabel: String, cancelLabel: String, onPick: (Long) -> Unit, onDismiss: () -> Unit) {
    var date by remember { mutableStateOf<LocalDate?>(null) }
    val today = LocalDate.now()
    if (date == null) {
        val state = rememberDatePickerState(
            initialSelectedDateMillis = today.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC).toEpochMilli(),
            selectableDates = object : androidx.compose.material3.SelectableDates {
                override fun isSelectableDate(utcTimeMillis: Long) =
                    !Instant.ofEpochMilli(utcTimeMillis).atZone(ZoneOffset.UTC).toLocalDate().isBefore(today)
            },
        )
        DatePickerDialog(
            onDismissRequest = onDismiss,
            confirmButton = {
                TextButton(onClick = {
                    state.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                }) { Text(confirmLabel) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(cancelLabel) } },
        ) { DatePicker(state) }
    } else {
        val time = rememberTimePickerState(initialHour = 8, initialMinute = 0)
        AlertDialog(
            onDismissRequest = onDismiss,
            text = { TimePicker(time) },
            confirmButton = {
                TextButton(onClick = {
                    val at = date!!.atTime(LocalTime.of(time.hour, time.minute)).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
                    if (at > System.currentTimeMillis()) onPick(at) else onDismiss()
                }) { Text(confirmLabel) }
            },
            dismissButton = { TextButton(onClick = onDismiss) { Text(cancelLabel) } },
        )
    }
}

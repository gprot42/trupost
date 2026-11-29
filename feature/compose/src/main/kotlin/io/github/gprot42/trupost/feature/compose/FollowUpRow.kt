package io.github.gprot42.trupost.feature.compose

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.github.gprot42.trupost.core.data.currentFollowUpPresets
import io.github.gprot42.trupost.core.designsystem.component.TimeChoiceSheet
import io.github.gprot42.trupost.core.designsystem.component.TimeOption
import io.github.gprot42.trupost.core.designsystem.component.timeCancelLabel
import io.github.gprot42.trupost.core.designsystem.component.timeOkLabel
import io.github.gprot42.trupost.core.designsystem.component.timePickLabel
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.Space

/**
 * Under the subject: "Remind me if nobody replies", and once chosen, by when (with a button to take it off).
 * Only shown while follow-up reminders are switched on in Settings.
 */
@Composable
internal fun FollowUpRow(at: Long?, onChange: (Long?) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    val context = LocalContext.current
    if (choosing) {
        TimeChoiceSheet(
            title = stringResource(R.string.compose_follow_up_title),
            options = currentFollowUpPresets().map { (key, millis) -> TimeOption(followUpLabel(key), millis) },
            customLabel = timePickLabel(),
            confirmLabel = timeOkLabel(),
            cancelLabel = timeCancelLabel(),
            onPick = { millis -> choosing = false; onChange(millis) },
            onDismiss = { choosing = false },
        )
    }
    Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button) { choosing = true }.padding(horizontal = Space.gutter, vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(MailIcons.Clock, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(Space.m))
        val text = if (at == null) {
            stringResource(R.string.compose_follow_up_offer)
        } else {
            val flags = DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_ALL
            val day = DateUtils.formatDateTime(context, at, flags)
            stringResource(R.string.compose_follow_up_set, day)
        }
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = if (at == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f).padding(vertical = Space.s),
        )
        if (at != null) {
            IconButton(onClick = { onChange(null) }) {
                Icon(MailIcons.Close, stringResource(R.string.compose_follow_up_clear), Modifier.size(18.dp))
            }
        }
    }
}

@Composable
private fun followUpLabel(key: String): String = stringResource(
    when (key) {
        "TOMORROW" -> R.string.compose_follow_up_tomorrow
        "IN_THREE_DAYS" -> R.string.compose_follow_up_three_days
        "FRIDAY" -> R.string.compose_follow_up_friday
        else -> R.string.compose_follow_up_next_week
    },
)

package io.github.gprot42.trupost.feature.thread

import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.gprot42.trupost.core.designsystem.icon.MailIcons
import io.github.gprot42.trupost.core.designsystem.theme.MailTheme
import io.github.gprot42.trupost.core.designsystem.theme.Space
import io.github.gprot42.trupost.core.mime.CalendarInvite
import io.github.gprot42.trupost.core.mime.InviteAnswer
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * A meeting invitation found in a message: what, when, where and who, with Accept / Maybe / Decline (which email
 * the organiser a calendar reply) and a way to put it in the phone's calendar. Shows nothing for other messages.
 */
@Composable
internal fun InviteCard(calendar: String?, answer: (String) -> InviteAnswer?, onAnswer: (InviteAnswer) -> Unit) {
    val invite = remember(calendar) { calendar?.let { CalendarInvite.parse(it) } } ?: return
    val context = LocalContext.current
    val tint = MailTheme.colors.travel
    Column(
        Modifier
            .padding(horizontal = Space.l, vertical = Space.xs)
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(tint.container)
            .padding(Space.l),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(MailIcons.Clock, null, Modifier.size(18.dp), tint = tint.content)
            Text(
                stringResource(if (invite.isCancelled) R.string.invite_cancelled else R.string.invite_label),
                style = MaterialTheme.typography.labelLarge,
                color = tint.content,
                modifier = Modifier.padding(start = Space.s),
            )
        }
        Text(
            invite.summary.ifBlank { stringResource(R.string.invite_untitled) },
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(top = Space.xs),
        )
        whenText(invite)?.let { Text(it, style = MaterialTheme.typography.bodyMedium) }
        if (invite.location.isNotBlank()) Text(invite.location, style = MaterialTheme.typography.bodyMedium)
        (invite.organizerName ?: invite.organizerEmail)?.let {
            Text(
                stringResource(R.string.invite_from, it),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (invite.isRequest && invite.organizerEmail != null) AnswerChips(answer(invite.uid), onAnswer)
        if (!invite.isCancelled && invite.start != null) {
            TextButton(onClick = { addToCalendar(context, invite) }) { Text(stringResource(R.string.invite_add)) }
        }
    }
}

@Composable
private fun AnswerChips(current: InviteAnswer?, onAnswer: (InviteAnswer) -> Unit) {
    Row(Modifier.padding(top = Space.s).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(Space.s)) {
        InviteAnswer.entries.forEach { a ->
            FilterChip(
                selected = current == a,
                onClick = { onAnswer(a) },
                label = { Text(stringResource(a.labelRes())) },
                leadingIcon = if (current == a) ({ Icon(MailIcons.Check, null, Modifier.size(16.dp)) }) else null,
            )
        }
    }
}

/** "Thu 3 Dec, 10:00 – 11:00", a date range, or just the day for all-day events, in the phone's time zone. */
@Composable
private fun whenText(invite: CalendarInvite): String? {
    val start = invite.start ?: return null
    val zone = ZoneId.systemDefault()
    val day = DateTimeFormatter.ofLocalizedDate(FormatStyle.FULL).withZone(zone)
    val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).withZone(zone)
    val end = invite.end
    return when {
        invite.allDay -> day.format(start)
        end == null -> "${day.format(start)}, ${time.format(start)}"
        day.format(start) == day.format(end) -> "${day.format(start)}, ${time.format(start)} – ${time.format(end)}"
        else -> "${day.format(start)}, ${time.format(start)} – ${day.format(end)}, ${time.format(end)}"
    }
}

internal fun InviteAnswer.labelRes() = when (this) {
    InviteAnswer.ACCEPT -> R.string.invite_accept
    InviteAnswer.MAYBE -> R.string.invite_maybe
    InviteAnswer.DECLINE -> R.string.invite_decline
}

/** Hands the event to whichever calendar app the phone has; needs no calendar permission. */
private fun addToCalendar(context: Context, invite: CalendarInvite) {
    val intent = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI)
        .putExtra(CalendarContract.Events.TITLE, invite.summary)
        .putExtra(CalendarContract.Events.EVENT_LOCATION, invite.location)
        .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, invite.allDay)
    invite.start?.let { intent.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, it.toEpochMilli()) }
    invite.end?.let { intent.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, it.toEpochMilli()) }
    runCatching { context.startActivity(intent) }
}

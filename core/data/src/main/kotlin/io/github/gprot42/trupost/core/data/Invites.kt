package io.github.gprot42.trupost.core.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.mime.CalendarInvite
import io.github.gprot42.trupost.core.mime.InviteAnswer
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.OutgoingMessage
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject

private val Context.inviteStore by preferencesDataStore(name = "invites")

/**
 * Answers to meeting invitations. An answer is an ordinary email to the organiser carrying an iCalendar REPLY,
 * which is how every calendar system (Google, Outlook, iCloud) accepts them; nothing else is contacted.
 */
class Invites @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountDao: AccountDao,
    private val messageDao: MessageDao,
    private val engines: EngineRegistry,
) {
    /** What you answered, by event UID, so the card shows it next time. */
    val answers: Flow<Map<String, InviteAnswer>> = context.inviteStore.data.map { prefs ->
        prefs.asMap().mapNotNull { (key, value) ->
            val answer = InviteAnswer.entries.firstOrNull { it.name == value }
            if (answer != null) key.name to answer else null
        }.toMap()
    }

    /** Sends the answer for the invitation in [messageId]. Throws if it can't be sent (same errors as sending mail). */
    suspend fun respond(messageId: MessageId, answer: InviteAnswer, subject: (InviteAnswer, String) -> String) {
        val detail = checkNotNull(messageDao.getWithDetails(messageId.value)) { "message gone" }
        val parsed = detail.body?.calendar?.let { CalendarInvite.parse(it) }
        val invite = checkNotNull(parsed) { "no invitation in this message" }
        val organizer = checkNotNull(invite.organizerEmail) { "invitation has no organiser to answer" }
        val account = checkNotNull(accountDao.get(detail.message.accountId)).toModel()
        // Answer as the address that was invited: the account's own, or one of its aliases.
        val invited = (listOf(EmailAddress(account.email, account.displayName)) + account.aliases)
            .firstOrNull { me -> invite.attendees.any { it.equals(me.address, ignoreCase = true) } }
            ?: EmailAddress(account.email, account.displayName)
        val title = subject(answer, invite.summary)
        engines.forAccount(account).send(
            account,
            OutgoingMessage(
                from = invited.copy(name = invited.name ?: account.displayName),
                to = listOf(EmailAddress(organizer, invite.organizerName)),
                subject = title,
                body = title,
                inReplyTo = detail.message.messageIdHeader,
                calendarReply = invite.reply(answer, invited.address, invited.name ?: account.displayName),
            ),
        )
        context.inviteStore.edit { it[stringPreferencesKey(invite.uid)] = answer.name }
    }
}

package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.ThreadId
import io.github.gprot42.trupost.core.model.ThreadSummary
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton

data class Person(val address: String, val name: String, val messageCount: Int, val lastAt: Instant, val vip: Boolean)

data class LibraryAttachment(
    val attachment: Attachment,
    val from: String,
    val subject: String,
    val receivedAt: Instant,
    val threadId: ThreadId,
)

/** People and attachments, built from mail already on the phone (no contacts permission needed). */
@Singleton
class LibraryRepository @Inject constructor(
    private val messageDao: MessageDao,
    private val accountDao: AccountDao,
) {
    /** People who write to you: automated senders and your own addresses are left out. */
    val people: Flow<List<Person>> = combine(messageDao.observePeople(), accountDao.observeAll()) { rows, accounts ->
        val own = accounts.map { it.email.lowercase() }.toSet()
        rows.filter { it.address !in own && !ThreadSummary.isAutomated(it.address) }.map {
            Person(it.address, EmailAddress(it.address, it.name).displayName, it.messageCount, Instant.ofEpochMilli(it.lastAt), it.vip)
        }
    }

    val attachments: Flow<List<LibraryAttachment>> = messageDao.observeAttachments().map { rows ->
        rows.map {
            LibraryAttachment(
                attachment = it.attachment.toModel(),
                from = EmailAddress(it.fromAddress, it.fromName).displayName,
                subject = it.subject,
                receivedAt = Instant.ofEpochMilli(it.receivedAtMillis),
                threadId = ThreadId(it.threadId),
            )
        }
    }
}

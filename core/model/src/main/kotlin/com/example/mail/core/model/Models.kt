package com.example.mail.core.model

import java.time.Instant

@JvmInline
value class AccountId(val value: String)

/** Local message ID, unique across all accounts. */
@JvmInline
value class MessageId(val value: String)

/** Local thread ID, unique across all accounts. */
@JvmInline
value class ThreadId(val value: String)

/** DEMO accounts only exist in debug builds (sample mailbox for design review and testing). */
enum class Provider { GMAIL, MICROSOFT, IMAP, DEMO }

data class Account(
    val id: AccountId,
    val provider: Provider,
    val email: String,
    val displayName: String?,
    val needsReauth: Boolean = false,
    val signature: String = "",
)

/** Label/folder IDs shared across providers. Gmail uses these exact system label IDs. */
object SystemLabels {
    const val INBOX = "INBOX"
    const val UNREAD = "UNREAD"
    const val STARRED = "STARRED"
    const val SENT = "SENT"
    const val TRASH = "TRASH"
    const val SPAM = "SPAM"
}

/** Lightweight row for list screens; bodies are loaded lazily. */
data class MessageSummary(
    val id: MessageId,
    val accountId: AccountId,
    val threadId: ThreadId,
    val from: EmailAddress,
    val to: String,
    val subject: String,
    val snippet: String,
    val receivedAt: Instant,
    val isRead: Boolean,
    val isStarred: Boolean,
    val hasAttachments: Boolean,
    val cc: String = "",
    val listUnsubscribe: String? = null,
    val listUnsubscribePost: String? = null,
    val authResults: String? = null,
    val readReceiptRequested: Boolean = false,
)

/** One inbox row: the newest message of a thread plus thread-level counts. */
data class ThreadSummary(
    val threadId: ThreadId,
    val latest: MessageSummary,
    val messageCount: Int,
    val unreadCount: Int,
    /** Who started the thread; shown when the newest message is the user's own reply. */
    val firstSender: EmailAddress,
) {
    val isUnread: Boolean get() = unreadCount > 0

    companion object {
        /** No-reply, notifications, billing… : addresses no person reads. */
        fun isAutomated(address: String): Boolean = AUTOMATED.matches(address.substringBefore('@').lowercase())

        private val AUTOMATED = Regex(
            """(no-?reply|do-?not-?reply|notifications?|notify|alerts?|news(letter)?|updates?|info|billing|orders?|""" +
                """shipping|receipts?|marketing|mailer(-daemon)?|bounce|support|hello|team|trips|accounts?)([._+-].*)?""",
        )
    }

    /**
     * "Updates" vs "People": mailing lists and automated senders (no-reply, notifications…) are updates.
     * Judged on the other party, so a thread you replied to last is judged by who started it.
     */
    fun isUpdate(ownAddresses: Set<String>): Boolean {
        if (latest.listUnsubscribe != null) return true
        val other = if (latest.from.address.lowercase() in ownAddresses) firstSender else latest.from
        return isAutomated(other.address)
    }

    /** "Alice Chen, me" when the user replied last, otherwise the newest sender's name. */
    fun senderLabel(ownAddresses: Set<String>, me: String): String {
        val latestIsMine = latest.from.address.lowercase() in ownAddresses
        val firstIsMine = firstSender.address.lowercase() in ownAddresses
        return when {
            !latestIsMine -> latest.from.displayName
            firstIsMine -> me
            else -> "${firstSender.displayName}, $me"
        }
    }
}

data class MessageBody(val html: String?, val plainText: String?)

data class Attachment(
    val id: String,
    val messageId: MessageId,
    val filename: String,
    val mimeType: String,
    val sizeBytes: Long,
    val isInline: Boolean,
    val localPath: String?,
)

data class MessageDetail(
    val summary: MessageSummary,
    /** Null until the body has been fetched from the server. */
    val body: MessageBody?,
    val attachments: List<Attachment>,
)

/** A file to attach to an outgoing message; [path] is a local copy owned by the app. */
data class OutgoingAttachment(val filename: String, val mimeType: String, val path: String)

/** Everything needed to send one message, independent of provider. */
data class OutgoingMessage(
    val from: EmailAddress,
    val to: List<EmailAddress>,
    val cc: List<EmailAddress> = emptyList(),
    val bcc: List<EmailAddress> = emptyList(),
    val subject: String,
    val body: String,
    /** RFC 5322 Message-ID of the message being replied to, including angle brackets. */
    val inReplyTo: String? = null,
    val references: List<String> = emptyList(),
    /** Provider thread to file the message in (Gmail threadId), if replying. */
    val threadRemoteId: String? = null,
    val attachments: List<OutgoingAttachment> = emptyList(),
)

enum class DraftStatus { DRAFT, QUEUED, SCHEDULED, SENDING, FAILED }

data class DraftAttachment(val id: Long, val filename: String, val mimeType: String, val sizeBytes: Long, val path: String)

/** A message being written or waiting in the outbox. Recipients are kept as typed (comma-separated). */
data class Draft(
    val id: String,
    val accountId: AccountId,
    val to: String,
    val cc: String,
    val bcc: String,
    val subject: String,
    val body: String,
    val status: DraftStatus,
    val sendAtMillis: Long?,
    val error: String?,
    val attachments: List<DraftAttachment>,
    val isReply: Boolean,
    val updatedAtMillis: Long,
)

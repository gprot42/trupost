package io.github.gprot42.trupost.core.model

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
enum class Provider { GMAIL, MICROSOFT, IMAP, POP3, JMAP, EXCHANGE, DEMO }

data class Account(
    val id: AccountId,
    val provider: Provider,
    val email: String,
    val displayName: String?,
    val needsReauth: Boolean = false,
    val signature: String = "",
    /** Other addresses this account can send from (Gmail "Send mail as", or added by you for IMAP). */
    val aliases: List<EmailAddress> = emptyList(),
)

/** Label/folder IDs shared across providers. Gmail uses these exact system label IDs. */
object SystemLabels {
    const val INBOX = "INBOX"
    const val UNREAD = "UNREAD"
    const val STARRED = "STARRED"
    const val SENT = "SENT"
    const val TRASH = "TRASH"
    const val SPAM = "SPAM"

    /** IMAP and Outlook only: in the Archive folder. Gmail has no such label; archived there means "not in Inbox". */
    const val ARCHIVE = "ARCHIVE"

    /** A folder you made (IMAP folder path or Outlook folder ID), as a label: `folder:<id>`. */
    const val FOLDER_PREFIX = "folder:"

    /** Labels that say where a message is filed. A move replaces these; Gmail user labels are not among them. */
    fun isLocation(label: String) = label == INBOX || label == ARCHIVE || label == SPAM || label.startsWith(FOLDER_PREFIX)

    /** Where a message taken out of Trash belongs: where its other [labels] say it was, else the inbox. */
    fun placeOutOfTrash(labels: Set<String>): String =
        labels.firstOrNull(::isLocation) ?: SENT.takeIf { it in labels } ?: INBOX
}

/** A folder (IMAP, Outlook) or label (Gmail) the user made, for "Move to" and the mailbox list. */
data class MailFolder(
    val accountId: AccountId,
    /** The label messages carry locally when they're in it (Gmail label ID, or `folder:…`). */
    val labelId: String,
    val name: String,
    /** Gmail labels can be combined on one message; folders hold each message once. */
    val isLabel: Boolean,
)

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
    /** Set when this row is one message on its own ("group into conversations" is off), not the whole thread. */
    val onlyMessage: MessageId? = null,
) {
    val isUnread: Boolean get() = unreadCount > 0

    /** Unique per list row: several ungrouped messages can share a thread. */
    val rowId: String get() = onlyMessage?.value ?: threadId.value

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

data class MessageBody(
    val html: String?,
    val plainText: String?,
    /** The iCalendar text of a meeting invitation in this message, if it has one. */
    val calendar: String? = null,
)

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
/** A file to send. With [contentId] it is a picture shown inside the formatted text (`<img src="cid:…">`). */
data class OutgoingAttachment(val filename: String, val mimeType: String, val path: String, val contentId: String? = null)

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
    /** The formatted version of [body], sent alongside it; null for a plain-text message. */
    val html: String? = null,
    /** An iCalendar REPLY (accept/decline) to send as a `text/calendar; method=REPLY` part. */
    val calendarReply: String? = null,
    /**
     * The whole content (text, formatting, attachments) already encrypted with OpenPGP, as ASCII armour. When set
     * the message goes out as PGP/MIME and [body], [html] and [attachments] are not sent: they are inside.
     */
    val pgpEncrypted: String? = null,
    /**
     * The whole content encrypted with S/MIME (CMS EnvelopedData, in base64). When set the message goes out as
     * a "smime.p7m" and [body], [html] and [attachments] are not sent: they are inside.
     */
    val smimeEncrypted: String? = null,
    /** Value of the Autocrypt header: the sender's public key, so the other side can reply encrypted. */
    val autocrypt: String? = null,
    /** The Message-ID to send with (angle brackets included): fixed per draft, so replies can be matched to it. */
    val messageId: String? = null,
)

enum class DraftStatus { DRAFT, QUEUED, SCHEDULED, SENDING, FAILED }

data class DraftAttachment(
    val id: Long,
    val filename: String,
    val mimeType: String,
    val sizeBytes: Long,
    val path: String,
    /** Set for a picture placed in the text; [InlinePictures.marker] gives the text that stands for it. */
    val contentId: String? = null,
) {
    val isInlinePicture: Boolean get() = contentId != null
}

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
    /** Sending from an alias instead of the account's own address. */
    val fromAlias: EmailAddress? = null,
    /** The formatted body (bold, lists, links) as HTML; null for a plain-text draft. [body] is its plain text. */
    val bodyHtml: String? = null,
    /** "Remind me if nobody replies by" this time; null for no reminder. */
    val followUpAtMillis: Long? = null,
)

/** Narrows a search beyond its words. Anything left unset means "any". */
data class SearchFilters(
    /** Part of the sender's name or address. */
    val from: String = "",
    val hasAttachments: Boolean = false,
    val unread: Boolean = false,
    val starred: Boolean = false,
    /** Only mail received at or after this moment. */
    val since: Instant? = null,
    val account: AccountId? = null,
) {
    val isEmpty: Boolean get() = this == SearchFilters()
}

package io.github.gprot42.trupost.core.database.entity

import androidx.room.ColumnInfo
import androidx.room.Embedded
import androidx.room.Fts4
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Relation
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.Draft
import io.github.gprot42.trupost.core.model.DraftAttachment
import io.github.gprot42.trupost.core.model.DraftStatus
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.MessageBody
import io.github.gprot42.trupost.core.model.MessageDetail
import io.github.gprot42.trupost.core.model.MailFolder
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.MessageSummary
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.model.ThreadId
import io.github.gprot42.trupost.core.model.ThreadSummary
import java.time.Instant

@Entity(tableName = "accounts")
data class AccountEntity(
    @PrimaryKey val id: String,
    val provider: Provider,
    val email: String,
    val displayName: String?,
    /** Provider sync cursor: Gmail historyId, Graph delta link, IMAP HIGHESTMODSEQ. */
    val syncCursor: String? = null,
    val needsReauth: Boolean = false,
    val lastSyncAtMillis: Long? = null,
    /** Plain-text signature appended to new messages. */
    val signature: String = "",
    /** Provider-specific connection settings as JSON (IMAP/SMTP hosts and ports). Never contains secrets. */
    val serverConfig: String? = null,
    /** Other addresses you can send from on this account, one per line as "Name <address>". */
    @ColumnInfo(defaultValue = "")
    val aliases: String = "",
)

/** IDs are local and unique across accounts: `<accountId>|<remote id>`. */
@Entity(
    tableName = "messages",
    foreignKeys = [
        ForeignKey(
            entity = AccountEntity::class,
            parentColumns = ["id"],
            childColumns = ["accountId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    // (threadId, receivedAtMillis) serves both thread grouping and "first message in thread" lookups.
    indices = [Index("accountId"), Index("threadId", "receivedAtMillis"), Index("receivedAtMillis"), Index("accountId", "remoteId")],
)
data class MessageEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val threadId: String,
    val remoteId: String,
    val fromAddress: String,
    val fromName: String?,
    val toLine: String,
    val subject: String,
    val snippet: String,
    val receivedAtMillis: Long,
    val isRead: Boolean,
    val isStarred: Boolean,
    val hasAttachments: Boolean,
    val ccLine: String = "",
    val replyToLine: String = "",
    /** RFC 5322 Message-ID / References headers, needed to thread replies correctly. */
    val messageIdHeader: String? = null,
    val referencesHeader: String? = null,
    /** RFC 2369 / RFC 8058 headers, raw. See Unsubscriber in core:data. */
    val listUnsubscribe: String? = null,
    val listUnsubscribePost: String? = null,
    /** Authentication-Results added by your provider (SPF/DKIM/DMARC). Raw; parsed by core:safety. */
    val authResults: String? = null,
    /** The sender's Autocrypt header (their OpenPGP key), raw. Cleared once it has been looked at. */
    val autocrypt: String? = null,
    /** The sender asked for a read receipt. We never send one; the privacy report says so. */
    val readReceiptRequested: Boolean = false,
)

@Entity(
    tableName = "message_labels",
    primaryKeys = ["messageId", "labelId"],
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    // Covering index for "messages with label X" (the inbox query's inner lookup).
    indices = [Index("labelId", "messageId")],
)
data class MessageLabelEntity(val messageId: String, val labelId: String)

@Entity(
    tableName = "message_bodies",
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
)
data class MessageBodyEntity(
    @PrimaryKey val messageId: String,
    val html: String?,
    val plainText: String?,
    val fetchedAtMillis: Long,
    /** iCalendar text of a meeting invitation carried by the message, if any. */
    val calendar: String? = null,
)

@Entity(
    tableName = "attachments",
    foreignKeys = [
        ForeignKey(
            entity = MessageEntity::class,
            parentColumns = ["id"],
            childColumns = ["messageId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("messageId")],
)
data class AttachmentEntity(
    /** `<messageId>|<partId>` */
    @PrimaryKey val id: String,
    val messageId: String,
    /** Provider handle used to download the bytes (Gmail attachmentId). */
    val remoteId: String,
    val filename: String,
    val mimeType: String,
    val sizeBytes: Long,
    val isInline: Boolean,
    val contentId: String?,
    val localPath: String? = null,
)

/** A local change not yet confirmed by the server. See PendingOp in core:sync. */
@Entity(tableName = "pending_ops", indices = [Index("accountId")])
data class PendingOpEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountId: String,
    /** MODIFY, TRASH or UNTRASH */
    val kind: String,
    val addLabels: String = "",
    val removeLabels: String = "",
    val createdAtMillis: Long,
    val attempts: Int = 0,
)

@Entity(
    tableName = "pending_op_messages",
    primaryKeys = ["opId", "messageId"],
    foreignKeys = [
        ForeignKey(entity = PendingOpEntity::class, parentColumns = ["id"], childColumns = ["opId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("messageId")],
)
data class PendingOpMessageEntity(val opId: Long, val messageId: String)

/** A message being written, waiting in the outbox, or that failed to send. */
@Entity(
    tableName = "drafts",
    foreignKeys = [
        ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("accountId"), Index("status")],
)
data class DraftEntity(
    @PrimaryKey val id: String,
    val accountId: String,
    val toLine: String = "",
    val ccLine: String = "",
    val bccLine: String = "",
    val subject: String = "",
    val body: String = "",
    val inReplyToHeader: String? = null,
    val referencesHeader: String? = null,
    val threadRemoteId: String? = null,
    /** DRAFT, QUEUED (waiting out the undo window), SCHEDULED (send later), SENDING or FAILED */
    val status: String = STATUS_DRAFT,
    val sendAtMillis: Long? = null,
    val updatedAtMillis: Long,
    val error: String? = null,
    /** An alias to send from ("Name <address>"); null for the account's own address. */
    val fromAlias: String? = null,
    /** The body with formatting, as HTML; null when the draft is plain text. [body] always holds the plain text. */
    val bodyHtml: String? = null,
    /** The copy of this draft on the server (Gmail draft ID, IMAP location, Outlook message ID), once uploaded. */
    val remoteId: String? = null,
    /** Which version of the server copy this draft matches; a different one on the server means it changed elsewhere. */
    val remoteVersion: String? = null,
    /** [updatedAtMillis] of the content last uploaded. Later edits make the draft newer than its server copy. */
    @ColumnInfo(defaultValue = "0") val uploadedAtMillis: Long = 0,
    /** "Remind me if nobody replies by": set up when the message is sent. */
    val followUpAtMillis: Long? = null,
) {
    /** Changed on this device since it was last uploaded. */
    val isAheadOfServer: Boolean get() = updatedAtMillis > uploadedAtMillis

    companion object {
        const val STATUS_DRAFT = "DRAFT"
        const val STATUS_QUEUED = "QUEUED"
        const val STATUS_SCHEDULED = "SCHEDULED"
        const val STATUS_SENDING = "SENDING"
        const val STATUS_FAILED = "FAILED"
    }
}

@Entity(
    tableName = "draft_attachments",
    foreignKeys = [
        ForeignKey(entity = DraftEntity::class, parentColumns = ["id"], childColumns = ["draftId"], onDelete = ForeignKey.CASCADE),
    ],
    indices = [Index("draftId")],
)
data class DraftAttachmentEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val draftId: String,
    val filename: String,
    val mimeType: String,
    /** App-private copy, so the draft survives the source app revoking access. */
    val path: String,
    val sizeBytes: Long,
    /** Set for a picture placed in the text ("[Picture N]"), which is sent inside the message as cid:[contentId]. */
    val contentId: String? = null,
)

data class DraftWithAttachments(
    @Embedded val draft: DraftEntity,
    @Relation(parentColumn = "id", entityColumn = "draftId")
    val attachments: List<DraftAttachmentEntity>,
)

/** Per-folder sync cursor (IMAP UIDVALIDITY/UIDNEXT/MODSEQ, Graph delta link). */
@Entity(
    tableName = "folder_state",
    primaryKeys = ["accountId", "folder"],
    foreignKeys = [
        ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.CASCADE),
    ],
)
data class FolderStateEntity(
    val accountId: String,
    val folder: String,
    val uidValidity: Long? = null,
    val uidNext: Long? = null,
    val highestModSeq: Long? = null,
    val deltaLink: String? = null,
)

/** A folder or label the user made, as listed by the server. Refreshed on sync. */
@Entity(
    tableName = "folders",
    primaryKeys = ["accountId", "labelId"],
    foreignKeys = [ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.CASCADE)],
)
data class FolderEntity(
    val accountId: String,
    val labelId: String,
    val name: String,
    val isLabel: Boolean,
)

/** Full-text index over message headers and preview, kept in sync with `messages` by Room triggers. */
@Fts4(contentEntity = MessageEntity::class)
@Entity(tableName = "messages_fts")
data class MessageFts(
    val subject: String,
    val snippet: String,
    val fromName: String?,
    val fromAddress: String,
    val toLine: String,
)

/** A snoozed conversation. WOKEN rows stay so the conversation sorts to the top when it returns. */
@Entity(tableName = "snoozes", indices = [Index("state")])
data class SnoozeEntity(
    @PrimaryKey val threadId: String,
    val accountId: String,
    val untilMillis: Long,
    /** PENDING or WOKEN */
    val state: String = STATE_PENDING,
    val wokeAtMillis: Long? = null,
) {
    companion object {
        const val STATE_PENDING = "PENDING"
        const val STATE_WOKEN = "WOKEN"
    }
}

/** What the user decided about a sender. Addresses are stored lower-case. */
@Entity(tableName = "senders")
data class SenderEntity(
    @PrimaryKey val address: String,
    /** ALLOWED (passes the screener), BLOCKED, or null (no decision yet). */
    val decision: String? = null,
    /** True when the decision was inferred (e.g. you have written to them), not made by the user. */
    val automatic: Boolean = false,
    val vip: Boolean = false,
    val unsubscribedAtMillis: Long? = null,
) {
    companion object {
        const val ALLOWED = "ALLOWED"
        const val BLOCKED = "BLOCKED"
    }
}

@Entity(tableName = "muted_threads")
data class MutedThreadEntity(@PrimaryKey val threadId: String)

/** A sender with an unsubscribe link, for the subscriptions manager. */
data class SubscriptionRow(
    val fromAddress: String,
    val fromName: String?,
    val messageCount: Int,
    val latestAt: Long,
    val listUnsubscribe: String,
    val listUnsubscribePost: String?,
    val accountId: String,
)

/** Something the Assistant found in a message (package, flight, hotel, bill, receipt). */
@Entity(
    tableName = "assistant_items",
    foreignKeys = [ForeignKey(entity = MessageEntity::class, parentColumns = ["id"], childColumns = ["messageId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("messageId"), Index("threadId"), Index("kind")],
)
data class AssistantItemEntity(
    @PrimaryKey val id: String,
    val messageId: String,
    val threadId: String,
    val accountId: String,
    val fromAddress: String,
    /** PACKAGE, FLIGHT, HOTEL, BILL, RECEIPT */
    val kind: String,
    val title: String,
    val detail: String,
    val eventAtMillis: Long?,
    val reference: String?,
    val amount: String?,
    val url: String?,
    /** SCHEMA_ORG or PATTERN */
    val source: String,
    val reason: String,
    /** When the email arrived; used for "recent" when there is no event date. */
    val createdAtMillis: Long,
    val dismissed: Boolean = false,
    /** The finding's title, reason and detail in a form that can be put into any language; see core:assistant. */
    val label: String? = null,
    val labelArg: String? = null,
    val why: String? = null,
    /** Joined with the unit separator (U+001F). */
    val whyArgs: String? = null,
    val plainDetail: String? = null,
)

/** Marks a message as analysed, so each body is processed once. */
@Entity(
    tableName = "assistant_processed",
    foreignKeys = [ForeignKey(entity = MessageEntity::class, parentColumns = ["id"], childColumns = ["messageId"], onDelete = ForeignKey.CASCADE)],
)
data class AssistantProcessedEntity(@PrimaryKey val messageId: String, val atMillis: Long)

/** "Not correct": stop finding this kind of item in mail from this sender. */
@Entity(tableName = "assistant_suppressions", primaryKeys = ["address", "kind"])
data class AssistantSuppressionEntity(val address: String, val kind: String)

/**
 * A sorting rule you wrote: mail matching every condition you filled in gets [action]. Applied on this phone to
 * new inbox mail after each sync, in [position] order; the first rule that matches a message wins.
 */
@Entity(tableName = "sort_rules")
data class SortRuleEntity(
    @PrimaryKey val id: String,
    /** Only this account's mail; null for every account. Moving and labelling need an account. */
    val accountId: String?,
    val fromContains: String = "",
    val subjectContains: String = "",
    /** Matched against the To and Cc lines, which is how mailing lists are told apart. */
    val toContains: String = "",
    /** MOVE, LABEL, ARCHIVE, READ, STAR or TRASH. */
    val action: String,
    /** The folder or label for MOVE and LABEL. */
    val target: String? = null,
    val targetName: String? = null,
    val enabled: Boolean = true,
    val position: Int = 0,
    /** Mail received before this is left alone, unless you ask for the rule to be run on it. */
    val createdAtMillis: Long,
)

/** A message a rule has already acted on, so moving it back by hand isn't undone at the next sync. */
@Entity(tableName = "sort_rule_done")
data class SortRuleDoneEntity(@PrimaryKey val messageId: String, val atMillis: Long)

/** A message whose body is cached but hasn't been analysed yet. */
data class PendingAnalysis(
    @Embedded val message: MessageEntity,
    val html: String?,
    val plainText: String?,
)

/** One correspondent, aggregated from mail you received. */
data class PersonRow(
    val address: String,
    val name: String?,
    val messageCount: Int,
    val lastAt: Long,
    val vip: Boolean,
)

/** A real (non-inline) attachment with the message it came in. */
data class AttachmentRow(
    @Embedded val attachment: AttachmentEntity,
    val fromAddress: String,
    val fromName: String?,
    val subject: String,
    val receivedAtMillis: Long,
    val threadId: String,
)

data class ThreadRow(
    @Embedded val message: MessageEntity,
    val messageCount: Int,
    val unreadCount: Int,
    val firstSender: String,
    val firstSenderAddress: String,
)

data class MessageWithDetails(
    @Embedded val message: MessageEntity,
    @Relation(parentColumn = "id", entityColumn = "messageId")
    val body: MessageBodyEntity?,
    @Relation(parentColumn = "id", entityColumn = "messageId")
    val attachments: List<AttachmentEntity>,
)

fun AccountEntity.toModel() = Account(
    AccountId(id), provider, email, displayName, needsReauth, signature,
    aliases = aliases.lines().mapNotNull { EmailAddress.parseOne(it) },
)

fun FolderEntity.toModel() = MailFolder(AccountId(accountId), labelId, name, isLabel)

fun MessageEntity.toSummary() = MessageSummary(
    id = MessageId(id),
    accountId = AccountId(accountId),
    threadId = ThreadId(threadId),
    from = EmailAddress(fromAddress, fromName),
    to = toLine,
    cc = ccLine,
    subject = subject,
    snippet = snippet,
    receivedAt = Instant.ofEpochMilli(receivedAtMillis),
    isRead = isRead,
    isStarred = isStarred,
    hasAttachments = hasAttachments,
    listUnsubscribe = listUnsubscribe,
    listUnsubscribePost = listUnsubscribePost,
    authResults = authResults,
    readReceiptRequested = readReceiptRequested,
)

fun ThreadRow.toModel() = ThreadSummary(
    threadId = ThreadId(message.threadId),
    latest = message.toSummary(),
    messageCount = messageCount,
    unreadCount = unreadCount,
    firstSender = EmailAddress(firstSenderAddress, firstSender),
)

fun AttachmentEntity.toModel() = Attachment(
    id = id,
    messageId = MessageId(messageId),
    filename = filename,
    mimeType = mimeType,
    sizeBytes = sizeBytes,
    isInline = isInline,
    localPath = localPath,
)

fun MessageWithDetails.toModel() = MessageDetail(
    summary = message.toSummary(),
    body = body?.let { MessageBody(it.html, it.plainText, it.calendar) },
    attachments = attachments.map { it.toModel() },
)

fun DraftWithAttachments.toModel() = Draft(
    id = draft.id,
    accountId = AccountId(draft.accountId),
    to = draft.toLine,
    cc = draft.ccLine,
    bcc = draft.bccLine,
    subject = draft.subject,
    body = draft.body,
    status = runCatching { DraftStatus.valueOf(draft.status) }.getOrDefault(DraftStatus.DRAFT),
    sendAtMillis = draft.sendAtMillis,
    error = draft.error,
    attachments = attachments.map { DraftAttachment(it.id, it.filename, it.mimeType, it.sizeBytes, it.path, it.contentId) },
    isReply = draft.inReplyToHeader != null,
    updatedAtMillis = draft.updatedAtMillis,
    fromAlias = draft.fromAlias?.let { EmailAddress.parseOne(it) },
    bodyHtml = draft.bodyHtml,
    followUpAtMillis = draft.followUpAtMillis,
)

/**
 * An address book on a CardDAV server, read for address suggestions. The password is in the TokenStore under
 * "carddav:<id>". [accountId] is set when it was added from a mail account (for its name, and removed with it).
 */
@Entity(tableName = "address_books")
data class AddressBookEntity(
    @PrimaryKey val id: String,
    val url: String,
    val username: String,
    val displayName: String?,
    val accountId: String? = null,
    val lastSyncAtMillis: Long? = null,
    /** Why the last sync failed (shown in Settings); null when it worked. */
    val lastError: String? = null,
)

/** One card of an address book: its version tag (to see what changed), the name and addresses on it. */
@Entity(
    tableName = "address_book_cards",
    primaryKeys = ["bookId", "url"],
    foreignKeys = [ForeignKey(entity = AddressBookEntity::class, parentColumns = ["id"], childColumns = ["bookId"], onDelete = ForeignKey.CASCADE)],
)
data class AddressBookCardEntity(
    val bookId: String,
    val url: String,
    val etag: String?,
    val name: String?,
    /** Lower-case addresses, one per line. */
    val emails: String,
)

/**
 * A masked-address service: Fastmail Masked Email (through a JMAP account, [accountId]), SimpleLogin or addy.io
 * (an API key in the TokenStore under "masked:<id>"). [baseUrl] is set for self-hosted SimpleLogin or addy.io.
 */
@Entity(tableName = "masked_services")
data class MaskedServiceEntity(
    @PrimaryKey val id: String,
    /** FASTMAIL, SIMPLELOGIN or ADDY. */
    val kind: String,
    val label: String,
    val baseUrl: String? = null,
    val accountId: String? = null,
    val lastRefreshAtMillis: Long? = null,
    val lastError: String? = null,
)

/** One masked address, as last read from its service; kept so messages can be matched to it offline. */
@Entity(
    tableName = "masked_addresses",
    primaryKeys = ["serviceId", "remoteId"],
    indices = [Index("email")],
    foreignKeys = [ForeignKey(entity = MaskedServiceEntity::class, parentColumns = ["id"], childColumns = ["serviceId"], onDelete = ForeignKey.CASCADE)],
)
data class MaskedAddressEntity(
    val serviceId: String,
    val remoteId: String,
    /** Lower-case. */
    val email: String,
    val enabled: Boolean,
    /** What it is for, as written when it was made (or the website it was made for). */
    val note: String?,
    val createdAtMillis: Long?,
    /** Messages forwarded through it, where the service says. */
    val forwarded: Int? = null,
)

/**
 * A sent message waiting for a reply: if nobody has replied by [dueAtMillis], the conversation comes back to the
 * inbox with a reminder. Found again by its Message-ID, which the app gives each message it sends.
 */
@Entity(
    tableName = "follow_ups",
    foreignKeys = [ForeignKey(entity = AccountEntity::class, parentColumns = ["id"], childColumns = ["accountId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("accountId")],
)
data class FollowUpEntity(
    @PrimaryKey val messageIdHeader: String,
    val accountId: String,
    val subject: String,
    val sentAtMillis: Long,
    val dueAtMillis: Long,
)

/**
 * A translation already asked for, so opening the message again doesn't ask the AI (or wait) a second time. It lives
 * in the mail database, so it is encrypted on the phone exactly when your mail is. Only a handful are kept.
 */
@Entity(tableName = "translations")
data class TranslationEntity(
    /** A fingerprint of the messages' text and the language; it says nothing readable about either. */
    @PrimaryKey val key: String,
    val text: String,
    val createdAtMillis: Long,
)

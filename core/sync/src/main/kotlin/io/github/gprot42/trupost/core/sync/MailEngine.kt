package io.github.gprot42.trupost.core.sync

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.OutgoingMessage
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.model.SearchFilters
import java.time.Duration

/**
 * One implementation per provider (Gmail API, Microsoft Graph, IMAP).
 * Engines write into the local database; the UI never talks to an engine directly.
 */
interface MailEngine {
    val provider: Provider

    /** Full sync of the recent [window]. Also used to recover when the delta cursor has expired. */
    suspend fun initialSync(account: Account, window: Duration)

    /**
     * Incremental sync using the provider's cursor (Gmail historyId, Graph delta token, IMAP MODSEQ).
     * Falls back to [initialSync] when no cursor exists yet or the server rejects it; [window] is how far back
     * that full fetch goes (the "download mail from the last" setting).
     */
    suspend fun deltaSync(account: Account, window: Duration = DEFAULT_WINDOW): SyncResult

    /** Fetches the body and attachment list of one message and stores them locally. */
    suspend fun fetchBody(account: Account, messageId: MessageId)

    suspend fun downloadAttachment(account: Account, attachment: Attachment): ByteArray

    /**
     * The message exactly as the server has it (RFC 822 bytes), for checking signatures over the original and
     * for exporting. Null when the provider can't give it or the message is gone.
     */
    suspend fun rawMessage(account: Account, messageId: MessageId): ByteArray? = null

    /**
     * Apply a queued local change to the server. Must be idempotent: ops are retried.
     * Throws [PermanentFailureException] when retrying cannot help, [ReauthRequiredException] when access is gone.
     */
    suspend fun apply(account: Account, op: PendingOp)

    /** Sends a message. Same error contract as [apply]. */
    suspend fun send(account: Account, message: OutgoingMessage)

    /**
     * Server-side search (finds mail older than the sync window or matching on the body).
     * Matching messages are stored locally; returns their local IDs, best match first.
     * [filters] are applied as far as the server can (the caller filters the stored results again), and
     * [query] may be blank when there are filters.
     */
    suspend fun search(account: Account, query: String, filters: SearchFilters = SearchFilters()): List<MessageId>

    /**
     * Emits whenever the server says the inbox changed, for as long as it's collected. Only for engines that can
     * hold a connection open and be told (IMAP IDLE); others never emit and rely on polling.
     * Collect it only while the app is on screen: an always-open connection would drain the battery.
     */
    fun inboxChanges(account: Account): Flow<Unit> = emptyFlow()

    /**
     * Forgets the account's credentials (password, tokens) when it's removed from the app. Must not throw for
     * network problems: removal has to work offline. The account's mail is deleted separately.
     */
    suspend fun signOut(account: Account) {}

    /** Folders (IMAP, Outlook) or labels (Gmail) the user made: not Inbox, Sent, Trash and the like. */
    suspend fun listFolders(account: Account): List<RemoteFolder> = emptyList()

    /**
     * Fetches recent mail in one mailbox that regular sync doesn't follow (Spam, Archive, your folders and labels),
     * when it's opened. [labelId] is the local label: SPAM, ARCHIVE, a Gmail label ID, or `folder:…`.
     */
    suspend fun syncLabel(account: Account, labelId: String, window: Duration) {}

    /** Addresses this account may send from besides its own (Gmail's verified "Send mail as"). */
    suspend fun sendAsAliases(account: Account): List<io.github.gprot42.trupost.core.model.EmailAddress>? = null

    /** The out-of-office reply, or null if the provider has none that apps can reach (IMAP). */
    suspend fun autoReply(account: Account): AutoReply? = null

    /** May throw [MorePermissionNeededException] the first time (Gmail asks for one more permission). */
    suspend fun setAutoReply(account: Account, reply: AutoReply): Unit = throw UnsupportedOperationException("no out-of-office for this provider")

    companion object {
        val DEFAULT_WINDOW: Duration = Duration.ofDays(30)
    }
}

/** An out-of-office reply. [subject] is ignored by Outlook, which replies with the original subject. */
data class AutoReply(val enabled: Boolean, val subject: String, val message: String, val endsAtMillis: Long?)

/**
 * The provider wants the user to grant more access first. [resolution] is what the screen launches to ask
 * (on Android, Gmail's IntentSender); after they agree, the same call succeeds.
 */
class MorePermissionNeededException(val resolution: Any) : Exception("more permission needed")

/**
 * For engines whose provider keeps drafts on the server, so a message started on one device can be finished on
 * another. Same error contract as [MailEngine.apply].
 */
interface ServerDrafts {
    /**
     * Saves a message being written to the server's Drafts. [replaces] is the copy saved before, which this one
     * takes the place of. Null if it couldn't be saved in a way that can be found again.
     */
    suspend fun saveDraft(account: Account, message: OutgoingMessage, replaces: String?): RemoteDraft?

    /** Removes a draft's server copy (it was sent or discarded). Already gone is fine. */
    suspend fun deleteDraft(account: Account, remoteId: String)

    /** Every draft on the server, or null if this account has no Drafts folder. Cheap: no content is fetched. */
    suspend fun listDrafts(account: Account): List<RemoteDraft>?

    /** One server draft as a raw RFC 822 message, or null if it's gone. */
    suspend fun fetchDraft(account: Account, remoteId: String): ByteArray?
}

/**
 * For engines that can make, rename and remove the user's own folders (IMAP, Outlook, JMAP) or labels (Gmail).
 * Never used on Inbox, Sent, Trash and the like: only what [MailEngine.listFolders] returns.
 */
interface FolderEditing {
    /** Throws [FolderExistsException] if there is already one with that name. */
    suspend fun createFolder(account: Account, name: String): RemoteFolder

    /** The folder under its new name; its labelId may change (IMAP names folders by their path). */
    suspend fun renameFolder(account: Account, labelId: String, name: String): RemoteFolder

    /**
     * Removes a folder. A folder that still holds mail, or other folders, is refused with [FolderNotEmptyException]
     * so nothing is lost by accident; a Gmail label can always go, since the mail itself stays.
     */
    suspend fun deleteFolder(account: Account, labelId: String)
}

/**
 * For engines whose server can run your sorting rules itself, as mail arrives (IMAP servers with Sieve), so mail
 * is sorted even while the phone is off.
 */
interface ServerFilters {
    /** Whether this account's server takes filters from apps. Needs the network; false if it can't be reached. */
    suspend fun serverFiltersAvailable(account: Account): Boolean

    /** Replaces the filters this app keeps on the server with [filters], in order; an empty list removes them. */
    suspend fun setServerFilters(account: Account, filters: List<ServerFilter>)
}

/** One sorting rule as the server runs it: every condition that isn't blank must match. The first match decides. */
data class ServerFilter(
    val fromContains: String,
    val subjectContains: String,
    val toContains: String,
    val action: ServerFilterAction,
    /** The folder's label for [ServerFilterAction.MOVE] (`folder:…`). */
    val folderLabelId: String? = null,
)

enum class ServerFilterAction { MOVE, ARCHIVE, TRASH, READ, STAR }

/**
 * For engines whose provider can block senders itself (a Gmail filter, an Outlook or Exchange inbox rule, a Sieve
 * rule), so blocked mail also stays out of the inbox in other mail apps and on the web.
 */
interface ServerBlocking {
    /** Whether this account's server can block at all; some only can with an optional feature (JMAP Sieve). */
    suspend fun serverBlockingAvailable(account: Account): Boolean = true

    /**
     * Makes the block rules this app keeps on the server match [addresses] exactly: missing ones are added,
     * ones for senders no longer blocked are removed. Rules made by anything else are never touched.
     * Gmail may throw [MorePermissionNeededException] the first time.
     */
    suspend fun setServerBlocked(account: Account, addresses: Set<String>)
}

/** The server already runs filters made somewhere else ([name]), and can't run ours alongside them. */
class OtherFiltersException(val name: String) : Exception("the server already runs other filters: $name")

class FolderExistsException(name: String) : Exception("a folder called \"$name\" already exists")

class FolderNotEmptyException : Exception("folder isn't empty")

/** A draft's copy on the server. [version] changes whenever its content does. */
data class RemoteDraft(val remoteId: String, val version: String)

/** A folder or label as the server lists it. */
data class RemoteFolder(val labelId: String, val name: String, val isLabel: Boolean)

data class SyncResult(
    val changed: Int,
    val removed: Int,
    val cursor: String?,
    val fullResync: Boolean = false,
)

/** The user must sign in again (token revoked, scopes changed, password changed). */
class ReauthRequiredException(val accountId: AccountId, cause: Throwable? = null) :
    Exception("Account needs re-authentication", cause)

/** The server rejected an operation in a way retrying won't fix (message gone, invalid request). */
class PermanentFailureException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Optimistic local edits waiting to be pushed to the server. Expressed as label changes because
 * that maps 1:1 to Gmail and cleanly to IMAP flags/folders (archive = remove INBOX, read = remove UNREAD).
 */
sealed interface PendingOp {
    val messageIds: List<MessageId>

    data class Modify(
        override val messageIds: List<MessageId>,
        val addLabels: Set<String> = emptySet(),
        val removeLabels: Set<String> = emptySet(),
    ) : PendingOp

    data class Trash(override val messageIds: List<MessageId>) : PendingOp
    data class Untrash(override val messageIds: List<MessageId>) : PendingOp
}

/**
 * Work that rides along with each background sync, such as updating address books. Each task decides for itself
 * whether it is due; a failure in one never fails the sync.
 */
interface SyncCompanion {
    suspend fun run()
}

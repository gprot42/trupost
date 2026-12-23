package io.github.gprot42.trupost.core.database.dao

import androidx.room.Dao
import io.github.gprot42.trupost.core.database.entity.MaskedAddressEntity
import io.github.gprot42.trupost.core.database.entity.MaskedServiceEntity
import io.github.gprot42.trupost.core.database.entity.AddressBookCardEntity
import io.github.gprot42.trupost.core.database.entity.AddressBookEntity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.AttachmentEntity
import io.github.gprot42.trupost.core.database.entity.AttachmentRow
import io.github.gprot42.trupost.core.database.entity.PersonRow
import io.github.gprot42.trupost.core.database.entity.DraftAttachmentEntity
import io.github.gprot42.trupost.core.database.entity.DraftEntity
import io.github.gprot42.trupost.core.database.entity.DraftWithAttachments
import io.github.gprot42.trupost.core.database.entity.AssistantItemEntity
import io.github.gprot42.trupost.core.database.entity.AssistantProcessedEntity
import io.github.gprot42.trupost.core.database.entity.AssistantSuppressionEntity
import io.github.gprot42.trupost.core.database.entity.FolderEntity
import io.github.gprot42.trupost.core.database.entity.FolderStateEntity
import io.github.gprot42.trupost.core.database.entity.PendingAnalysis
import io.github.gprot42.trupost.core.database.entity.SenderEntity
import io.github.gprot42.trupost.core.database.entity.SnoozeEntity
import io.github.gprot42.trupost.core.database.entity.SortRuleDoneEntity
import io.github.gprot42.trupost.core.database.entity.SortRuleEntity
import io.github.gprot42.trupost.core.database.entity.SubscriptionRow
import io.github.gprot42.trupost.core.database.entity.PendingOpEntity
import io.github.gprot42.trupost.core.database.entity.PendingOpMessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageBodyEntity
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.MessageLabelEntity
import io.github.gprot42.trupost.core.database.entity.FollowUpEntity
import io.github.gprot42.trupost.core.database.entity.TranslationEntity
import io.github.gprot42.trupost.core.database.entity.MessageWithDetails
import io.github.gprot42.trupost.core.database.entity.ThreadRow
import kotlinx.coroutines.flow.Flow

/** The search filters as SQL over `messages m`; each one is off at its empty value. */
private const val SearchFiltersSql = """
    (:sender = '' OR m.fromAddress LIKE '%' || :sender || '%' OR m.fromName LIKE '%' || :sender || '%')
    AND (:attachments = 0 OR m.hasAttachments = 1)
    AND (:unread = 0 OR m.isRead = 0)
    AND (:starred = 0 OR m.isStarred = 1)
    AND m.receivedAtMillis >= :since
    AND (:account IS NULL OR m.accountId = :account)
"""

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts ORDER BY email")
    fun observeAll(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts ORDER BY email")
    suspend fun getAll(): List<AccountEntity>

    @Query("SELECT * FROM accounts WHERE id = :id")
    suspend fun get(id: String): AccountEntity?

    /** Adds a new account; keeps the existing row (and its sync cursor) if it is already there. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(account: AccountEntity)

    @Query("UPDATE accounts SET syncCursor = :cursor, lastSyncAtMillis = :at WHERE id = :id")
    suspend fun updateCursor(id: String, cursor: String?, at: Long)

    @Query("UPDATE accounts SET needsReauth = :needsReauth WHERE id = :id")
    suspend fun setNeedsReauth(id: String, needsReauth: Boolean)

    @Query("UPDATE accounts SET serverConfig = :config WHERE id = :id")
    suspend fun setServerConfig(id: String, config: String?)

    @Query("UPDATE accounts SET signature = :signature WHERE id = :id")
    suspend fun setSignature(id: String, signature: String)

    @Query("UPDATE accounts SET aliases = :aliases WHERE id = :id")
    suspend fun setAliases(id: String, aliases: String)

    @Query("UPDATE accounts SET displayName = :name WHERE id = :id")
    suspend fun setDisplayName(id: String, name: String?)

    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun delete(id: String)
}

/** Everything needed to remove an account and all its data. */
@Dao
interface AccountRemovalDao {
    /** Downloaded attachment files and draft attachment copies for an account, to delete from disk. */
    @Query(
        """
        SELECT a.localPath FROM attachments a JOIN messages m ON m.id = a.messageId
        WHERE m.accountId = :id AND a.localPath IS NOT NULL
        UNION ALL
        SELECT da.path FROM draft_attachments da JOIN drafts d ON d.id = da.draftId WHERE d.accountId = :id
        """,
    )
    suspend fun localFiles(id: String): List<String>

    @Query("DELETE FROM pending_ops WHERE accountId = :id")
    suspend fun deletePendingOps(id: String)

    @Query("DELETE FROM snoozes WHERE accountId = :id")
    suspend fun deleteSnoozes(id: String)

    /** Thread IDs start with `<accountId>|`. Not LIKE: addresses can contain `_` and `%`. */
    @Query("DELETE FROM muted_threads WHERE substr(threadId, 1, length(:prefix)) = :prefix")
    suspend fun deleteMutedWithPrefix(prefix: String)

    /** Rules for this account only; rules for every account stay. */
    @Query("DELETE FROM sort_rules WHERE accountId = :id")
    suspend fun deleteSortRules(id: String)

    /**
     * Deletes an account and everything stored for it. Messages, bodies, labels, attachments, drafts,
     * folder state and assistant items go with the account row (foreign-key cascades); the rest is here.
     * Sender decisions (VIP, blocked, allowed) are kept: they're about people, not accounts.
     */
    @Transaction
    suspend fun deleteWithData(id: String) {
        deletePendingOps(id)
        deleteSnoozes(id)
        deleteMutedWithPrefix("$id|")
        deleteSortRules(id)
        deleteAccount(id)
    }

    @Query("DELETE FROM accounts WHERE id = :id")
    suspend fun deleteAccount(id: String)
}

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders WHERE (:accountId IS NULL OR accountId = :accountId) ORDER BY accountId, name COLLATE NOCASE")
    fun observe(accountId: String?): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders WHERE accountId = :accountId ORDER BY name COLLATE NOCASE")
    suspend fun forAccount(accountId: String): List<FolderEntity>

    @Query("DELETE FROM folders WHERE accountId = :accountId")
    suspend fun clear(accountId: String)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(folders: List<FolderEntity>)

    /** The server's list replaces ours: renamed and deleted folders go too. */
    @Transaction
    suspend fun replace(accountId: String, folders: List<FolderEntity>) {
        clear(accountId)
        insertAll(folders)
    }
}

/** A message that came with an Autocrypt header. */
data class AutocryptRow(val id: String, val fromAddress: String, val autocrypt: String, val authResults: String?)

/** An attachment file kept on this phone. */
data class DownloadedFile(val id: String, val path: String)

@Dao
interface MessageDao {

    /**
     * One row per thread that has at least one message with [labelId], newest thread first.
     * Uses SQLite's bare-column rule: with a single MAX() aggregate, m.* comes from the row holding the max.
     */
    /**
     * One row per thread that has at least one message with [labelId], newest first.
     * A thread that just came back from snooze sorts by its wake-up time.
     * [screen]: 0 = everything, 1 = only screened-in threads, 2 = only threads waiting in the screener.
     * A thread is screened in if any message in it is from an ALLOWED sender or was sent by you.
     * Uses SQLite's bare-column rule: with a single MAX() aggregate, m.* comes from the row holding the max.
     */
    @Query(
        """
        SELECT m.*, COUNT(*) AS messageCount,
               SUM(CASE WHEN m.isRead = 0 THEN 1 ELSE 0 END) AS unreadCount,
               MAX(m.receivedAtMillis) AS latestAt,
               (SELECT COALESCE(NULLIF(f.fromName, ''), f.fromAddress) FROM messages f
                WHERE f.threadId = m.threadId ORDER BY f.receivedAtMillis LIMIT 1) AS firstSender,
               (SELECT f.fromAddress FROM messages f
                WHERE f.threadId = m.threadId ORDER BY f.receivedAtMillis LIMIT 1) AS firstSenderAddress,
               (SELECT s.wokeAtMillis FROM snoozes s WHERE s.threadId = m.threadId AND s.state = 'WOKEN') AS wokeAt
        FROM messages m
        WHERE m.threadId IN (
            SELECT m2.threadId FROM messages m2
            JOIN message_labels l ON l.messageId = m2.id
            WHERE l.labelId = :labelId AND (:accountId IS NULL OR m2.accountId = :accountId)
              AND (:labelId IN ('TRASH', 'SPAM') OR NOT EXISTS (
                  SELECT 1 FROM message_labels x
                  WHERE x.messageId = m2.id AND x.labelId IN ('TRASH', 'SPAM')
              ))
        )
        AND (:screen = 0 OR (:screen = 1) = EXISTS (
            SELECT 1 FROM messages t
            WHERE t.threadId = m.threadId AND (
                lower(t.fromAddress) IN (SELECT address FROM senders WHERE decision = 'ALLOWED')
                OR EXISTS (SELECT 1 FROM message_labels tl WHERE tl.messageId = t.id AND tl.labelId = 'SENT')
            )
        ))
        GROUP BY m.threadId
        ORDER BY MAX(latestAt, COALESCE(wokeAt, 0)) DESC
        LIMIT :limit
        """,
    )
    @androidx.room.RewriteQueriesToDropUnusedColumns
    fun observeThreadsWithLabel(labelId: String, accountId: String? = null, screen: Int = 0, limit: Int = 500): Flow<List<ThreadRow>>

    /**
     * One row per message with [labelId], newest first: the list when "group into conversations" is off.
     * Same row shape and screener rule as [observeThreadsWithLabel], with a count of one.
     */
    @Query(
        """
        SELECT m.*, 1 AS messageCount,
               CASE WHEN m.isRead = 0 THEN 1 ELSE 0 END AS unreadCount,
               COALESCE(NULLIF(m.fromName, ''), m.fromAddress) AS firstSender,
               m.fromAddress AS firstSenderAddress
        FROM messages m JOIN message_labels l ON l.messageId = m.id
        WHERE l.labelId = :labelId AND (:accountId IS NULL OR m.accountId = :accountId)
          AND (:labelId IN ('TRASH', 'SPAM') OR NOT EXISTS (
              SELECT 1 FROM message_labels x WHERE x.messageId = m.id AND x.labelId IN ('TRASH', 'SPAM')
          ))
          AND (:screen = 0 OR (:screen = 1) = EXISTS (
              SELECT 1 FROM messages t
              WHERE t.threadId = m.threadId AND (
                  lower(t.fromAddress) IN (SELECT address FROM senders WHERE decision = 'ALLOWED')
                  OR EXISTS (SELECT 1 FROM message_labels tl WHERE tl.messageId = t.id AND tl.labelId = 'SENT')
              )
          ))
        ORDER BY m.receivedAtMillis DESC
        LIMIT :limit
        """,
    )
    fun observeMessagesWithLabel(labelId: String, accountId: String? = null, screen: Int = 0, limit: Int = 500): Flow<List<ThreadRow>>

    /**
     * Archived conversations: ones with a message that's filed somewhere other than the inbox, sent, spam or trash
     * (Gmail's archived mail, the IMAP/Outlook Archive folder, your own folders). Same row shape as above.
     */
    @Query(
        """
        SELECT m.*, COUNT(*) AS messageCount,
               SUM(CASE WHEN m.isRead = 0 THEN 1 ELSE 0 END) AS unreadCount,
               MAX(m.receivedAtMillis) AS latestAt,
               (SELECT COALESCE(NULLIF(f.fromName, ''), f.fromAddress) FROM messages f
                WHERE f.threadId = m.threadId ORDER BY f.receivedAtMillis LIMIT 1) AS firstSender,
               (SELECT f.fromAddress FROM messages f
                WHERE f.threadId = m.threadId ORDER BY f.receivedAtMillis LIMIT 1) AS firstSenderAddress
        FROM messages m
        WHERE m.threadId IN (
            SELECT m2.threadId FROM messages m2
            WHERE (:accountId IS NULL OR m2.accountId = :accountId)
              AND NOT EXISTS (
                  SELECT 1 FROM message_labels x
                  WHERE x.messageId = m2.id AND x.labelId IN ('INBOX', 'SENT', 'SPAM', 'TRASH')
              )
        )
        AND m.threadId NOT IN (
            SELECT m3.threadId FROM messages m3 JOIN message_labels y ON y.messageId = m3.id WHERE y.labelId = 'INBOX'
        )
        GROUP BY m.threadId
        ORDER BY latestAt DESC
        LIMIT :limit
        """,
    )
    @androidx.room.RewriteQueriesToDropUnusedColumns
    fun observeArchived(accountId: String? = null, limit: Int = 500): Flow<List<ThreadRow>>

    /** Snoozed conversations (still waiting), soonest first. */
    @Query(
        """
        SELECT m.*, COUNT(*) AS messageCount,
               SUM(CASE WHEN m.isRead = 0 THEN 1 ELSE 0 END) AS unreadCount,
               MAX(m.receivedAtMillis) AS latestAt,
               (SELECT COALESCE(NULLIF(f.fromName, ''), f.fromAddress) FROM messages f
                WHERE f.threadId = m.threadId ORDER BY f.receivedAtMillis LIMIT 1) AS firstSender,
               (SELECT f.fromAddress FROM messages f
                WHERE f.threadId = m.threadId ORDER BY f.receivedAtMillis LIMIT 1) AS firstSenderAddress,
               s.untilMillis AS snoozedUntil
        FROM messages m JOIN snoozes s ON s.threadId = m.threadId
        WHERE s.state = 'PENDING' AND (:accountId IS NULL OR m.accountId = :accountId)
          AND m.id NOT IN (SELECT messageId FROM message_labels WHERE labelId IN ('TRASH', 'SPAM'))
        GROUP BY m.threadId
        ORDER BY snoozedUntil
        """,
    )
    @androidx.room.RewriteQueriesToDropUnusedColumns
    fun observeSnoozed(accountId: String? = null): Flow<List<ThreadRow>>

    @Transaction
    @Query("SELECT * FROM messages WHERE threadId = :threadId ORDER BY receivedAtMillis")
    fun observeThread(threadId: String): Flow<List<MessageWithDetails>>

    @Query("SELECT * FROM messages WHERE threadId = :threadId ORDER BY receivedAtMillis")
    suspend fun getThread(threadId: String): List<MessageEntity>

    @Transaction
    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun getWithDetails(id: String): MessageWithDetails?

    @Query("SELECT * FROM messages WHERE id = :id")
    suspend fun get(id: String): MessageEntity?

    @Query(
        """
        SELECT m.* FROM messages m
        JOIN message_labels l ON l.messageId = m.id
        LEFT JOIN message_bodies b ON b.messageId = m.id
        WHERE m.accountId = :accountId AND l.labelId = :labelId AND b.messageId IS NULL
        ORDER BY m.receivedAtMillis DESC
        LIMIT :limit
        """,
    )
    suspend fun missingBodies(accountId: String, labelId: String, limit: Int): List<MessageEntity>

    /**
     * Downloadable attachments of the newest inbox mail that aren't on the phone yet, smallest first within each
     * message so a large file doesn't hold up the rest.
     */
    @Query(
        """
        SELECT a.* FROM attachments a
        JOIN messages m ON m.id = a.messageId
        JOIN message_labels l ON l.messageId = m.id AND l.labelId = 'INBOX'
        WHERE m.accountId = :accountId AND a.localPath IS NULL AND a.isInline = 0 AND a.sizeBytes <= :maxBytes
          AND m.receivedAtMillis >= :since
        ORDER BY m.receivedAtMillis DESC, a.sizeBytes
        LIMIT :limit
        """,
    )
    suspend fun attachmentsToPrefetch(accountId: String, since: Long, maxBytes: Long, limit: Int): List<AttachmentEntity>

    /**
     * Drops mail older than the "download mail from the last" window, when it is made shorter. Keeps anything with a change still waiting to reach the
     * server, and snoozed conversations, which are meant to come back.
     */
    @Query(
        """
        DELETE FROM messages WHERE accountId = :accountId AND receivedAtMillis < :before
          AND id NOT IN (SELECT messageId FROM pending_op_messages)
          AND threadId NOT IN (SELECT threadId FROM snoozes)
        """,
    )
    suspend fun deleteOlderThan(accountId: String, before: Long): Int

    /** Downloaded attachment files of the mail [deleteOlderThan] would remove, to delete from disk first. */
    @Query(
        """
        SELECT a.localPath FROM attachments a JOIN messages m ON m.id = a.messageId
        WHERE m.accountId = :accountId AND m.receivedAtMillis < :before AND a.localPath IS NOT NULL
          AND m.id NOT IN (SELECT messageId FROM pending_op_messages)
          AND m.threadId NOT IN (SELECT threadId FROM snoozes)
        """,
    )
    suspend fun localFilesOlderThan(accountId: String, before: Long): List<String>

    @Query("SELECT EXISTS(SELECT 1 FROM message_bodies WHERE messageId = :messageId)")
    suspend fun hasBody(messageId: String): Boolean

    /** The stored body of the message with this Message-ID header (the one a reply answers), if it was fetched. */
    @Query(
        """
        SELECT b.* FROM message_bodies b JOIN messages m ON m.id = b.messageId
        WHERE m.accountId = :accountId AND m.messageIdHeader = :header LIMIT 1
        """,
    )
    suspend fun bodyByHeader(accountId: String, header: String): MessageBodyEntity?

    /** The conversation of the message with this Message-ID header, as this account has it. */
    @Query("SELECT threadId FROM messages WHERE accountId = :accountId AND messageIdHeader = :header LIMIT 1")
    suspend fun threadIdByHeader(accountId: String, header: String): String?

    @Upsert
    suspend fun upsertMessages(messages: List<MessageEntity>)

    @Query("DELETE FROM message_labels WHERE messageId IN (:messageIds)")
    suspend fun clearLabels(messageIds: List<String>)

    /** Takes a label that no longer exists (a deleted folder or Gmail label) off the account's messages. */
    @Query("DELETE FROM message_labels WHERE labelId = :labelId AND messageId IN (SELECT id FROM messages WHERE accountId = :accountId)")
    suspend fun removeLabel(accountId: String, labelId: String)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertLabels(labels: List<MessageLabelEntity>)

    /** Upsert keeps existing rows in place (no delete), so cached bodies and attachments survive. */
    @Transaction
    suspend fun upsertWithLabels(messages: List<MessageEntity>, labels: List<MessageLabelEntity>) {
        if (messages.isEmpty()) return
        upsertMessages(messages)
        clearLabels(messages.map { it.id })
        insertLabels(labels)
    }

    @Query("DELETE FROM messages WHERE id IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query("DELETE FROM messages WHERE accountId = :accountId")
    suspend fun deleteAllForAccount(accountId: String)

    @Upsert
    suspend fun upsertBody(body: MessageBodyEntity)

    @Query("DELETE FROM attachments WHERE messageId = :messageId")
    suspend fun clearAttachments(messageId: String)

    @Upsert
    suspend fun upsertAttachments(attachments: List<AttachmentEntity>)

    @Transaction
    suspend fun saveBody(body: MessageBodyEntity, attachments: List<AttachmentEntity>) {
        upsertBody(body)
        clearAttachments(body.messageId)
        upsertAttachments(attachments)
    }

    @Query("SELECT * FROM attachments WHERE id = :id")
    suspend fun attachment(id: String): AttachmentEntity?

    @Query("UPDATE attachments SET localPath = :path WHERE id = :id")
    suspend fun setAttachmentPath(id: String, path: String)

    /** Messages whose Autocrypt header hasn't been looked at yet. */
    @Query("SELECT id, fromAddress, autocrypt, authResults FROM messages WHERE autocrypt IS NOT NULL LIMIT :limit")
    suspend fun autocryptPending(limit: Int): List<AutocryptRow>

    @Query("UPDATE messages SET autocrypt = NULL WHERE id IN (:ids)")
    suspend fun autocryptDone(ids: List<String>)

    /** Attachment files kept on this phone that belong to mail received before [before]. */
    @Query(
        """
        SELECT a.id AS id, a.localPath AS path FROM attachments a JOIN messages m ON m.id = a.messageId
        WHERE a.localPath IS NOT NULL AND m.receivedAtMillis < :before
        """,
    )
    suspend fun downloadedFilesBefore(before: Long): List<DownloadedFile>

    /** The files were deleted from the phone; they download again when opened. */
    @Query("UPDATE attachments SET localPath = NULL WHERE id IN (:ids)")
    suspend fun forgetDownloadedFiles(ids: List<String>)

    @Query("SELECT * FROM messages WHERE threadId IN (:threadIds)")
    suspend fun messagesInThreads(threadIds: List<String>): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE id IN (:ids)")
    suspend fun getMany(ids: List<String>): List<MessageEntity>

    @Query("SELECT * FROM messages WHERE accountId = :accountId AND remoteId IN (:remoteIds)")
    suspend fun findByRemoteIds(accountId: String, remoteIds: List<String>): List<MessageEntity>

    /** Remote IDs starting with [prefix] (IMAP encodes the folder as a prefix). */
    @Query("SELECT remoteId FROM messages WHERE accountId = :accountId AND substr(remoteId, 1, length(:prefix)) = :prefix")
    suspend fun remoteIdsWithPrefix(accountId: String, prefix: String): List<String>

    /** Remote IDs starting with [prefix] of the account's messages that carry [labelId] (e.g. those in Trash). */
    @Query(
        """
        SELECT m.remoteId FROM messages m JOIN message_labels l ON l.messageId = m.id
        WHERE m.accountId = :accountId AND l.labelId = :labelId AND substr(m.remoteId, 1, length(:prefix)) = :prefix
        """,
    )
    suspend fun remoteIdsWithLabel(accountId: String, labelId: String, prefix: String): List<String>

    @Query("DELETE FROM messages WHERE accountId = :accountId AND remoteId IN (:remoteIds)")
    suspend fun deleteByRemoteIds(accountId: String, remoteIds: List<String>)

    @Query("UPDATE messages SET remoteId = :remoteId WHERE id = :id")
    suspend fun updateRemoteId(id: String, remoteId: String)

    @Query("UPDATE messages SET snippet = :snippet WHERE id = :id AND snippet = ''")
    suspend fun setSnippetIfEmpty(id: String, snippet: String)

    /** [match] must already be FTS syntax; see SearchQuery. The rest narrow the result; see [SearchFiltersSql]. */
    @Query(
        """
        SELECT m.* FROM messages m JOIN messages_fts f ON m.rowid = f.rowid
        WHERE messages_fts MATCH :match AND """ + SearchFiltersSql + """
        ORDER BY m.receivedAtMillis DESC LIMIT :limit
        """,
    )
    @Suppress("LongParameterList") // one parameter per filter, bound by name in the query
    suspend fun searchLocal(
        match: String,
        sender: String = "",
        attachments: Boolean = false,
        unread: Boolean = false,
        starred: Boolean = false,
        since: Long = 0,
        account: String? = null,
        limit: Int = 200,
    ): List<MessageEntity>

    /** A search with filters and no words. */
    @Query("SELECT m.* FROM messages m WHERE " + SearchFiltersSql + " ORDER BY m.receivedAtMillis DESC LIMIT :limit")
    @Suppress("LongParameterList")
    suspend fun filterLocal(
        sender: String,
        attachments: Boolean,
        unread: Boolean,
        starred: Boolean,
        since: Long,
        account: String?,
        limit: Int = 200,
    ): List<MessageEntity>

    /** Which of [ids] pass the filters: server hits are checked here, since servers apply only some of them. */
    @Query("SELECT m.id FROM messages m WHERE m.id IN (:ids) AND " + SearchFiltersSql)
    @Suppress("LongParameterList")
    suspend fun idsPassing(
        ids: List<String>,
        sender: String,
        attachments: Boolean,
        unread: Boolean,
        starred: Boolean,
        since: Long,
        account: String?,
    ): List<String>

    @Query("SELECT * FROM messages WHERE id IN (:ids) ORDER BY receivedAtMillis DESC")
    fun observeMessages(ids: List<String>): Flow<List<MessageEntity>>

    /** INBOX messages received after [since], for notifications and post-sync rules. */
    @Query(
        """
        SELECT m.* FROM messages m JOIN message_labels l ON l.messageId = m.id
        WHERE l.labelId = 'INBOX' AND m.accountId = :accountId AND m.receivedAtMillis > :since
        ORDER BY m.receivedAtMillis
        """,
    )
    suspend fun inboxSince(accountId: String, since: Long): List<MessageEntity>

    @Query(
        """
        SELECT m.* FROM messages m JOIN message_labels l ON l.messageId = m.id
        WHERE l.labelId = 'INBOX' AND m.receivedAtMillis > :since
        """,
    )
    suspend fun inboxAfter(since: Long): List<MessageEntity>

    @Query("SELECT MAX(receivedAtMillis) FROM messages WHERE accountId = :accountId")
    suspend fun latestReceivedAt(accountId: String): Long?

    /** Senders that offer unsubscribe, newest first, excluding ones already unsubscribed or blocked. */
    @Query(
        """
        SELECT lower(m.fromAddress) AS fromAddress, m.fromName AS fromName, COUNT(*) AS messageCount,
               MAX(m.receivedAtMillis) AS latestAt, m.listUnsubscribe AS listUnsubscribe,
               m.listUnsubscribePost AS listUnsubscribePost, m.accountId AS accountId
        FROM messages m
        WHERE m.listUnsubscribe IS NOT NULL AND m.listUnsubscribe != ''
          AND lower(m.fromAddress) NOT IN (
              SELECT address FROM senders WHERE unsubscribedAtMillis IS NOT NULL OR decision = 'BLOCKED'
          )
        GROUP BY lower(m.fromAddress)
        ORDER BY messageCount DESC, latestAt DESC
        """,
    )
    fun observeSubscriptions(): Flow<List<SubscriptionRow>>

    @Query("SELECT * FROM messages WHERE lower(fromAddress) = :address")
    suspend fun fromSender(address: String): List<MessageEntity>

    /** To and Cc lines of mail you sent, newest first: the people you write to, for address suggestions. */
    @Query(
        """
        SELECT m.toLine || ', ' || m.ccLine FROM messages m JOIN message_labels l ON l.messageId = m.id
        WHERE l.labelId = 'SENT' ORDER BY m.receivedAtMillis DESC LIMIT :limit
        """,
    )
    suspend fun sentRecipientLines(limit: Int): List<String>

    @Query(
        """
        SELECT lower(m.fromAddress) AS address, MAX(m.fromName) AS name, COUNT(*) AS messageCount,
               MAX(m.receivedAtMillis) AS lastAt, COALESCE(MAX(s.vip), 0) AS vip
        FROM messages m LEFT JOIN senders s ON s.address = lower(m.fromAddress)
        WHERE m.fromAddress != ''
        GROUP BY lower(m.fromAddress)
        ORDER BY lastAt DESC
        """,
    )
    fun observePeople(): Flow<List<PersonRow>>

    @Query(
        """
        SELECT a.*, m.fromAddress AS fromAddress, m.fromName AS fromName, m.subject AS subject,
               m.receivedAtMillis AS receivedAtMillis, m.threadId AS threadId
        FROM attachments a JOIN messages m ON m.id = a.messageId
        WHERE a.isInline = 0
        ORDER BY m.receivedAtMillis DESC LIMIT 1000
        """,
    )
    fun observeAttachments(): Flow<List<AttachmentRow>>

    @Query("SELECT COUNT(*) FROM messages WHERE lower(fromAddress) = :address")
    suspend fun countFrom(address: String): Int

    /** An account's messages on this phone, oldest first; only those with [labelId] when it is given. */
    @Query(
        """
        SELECT m.* FROM messages m WHERE m.accountId = :accountId
        AND (:labelId IS NULL OR EXISTS (SELECT 1 FROM message_labels l WHERE l.messageId = m.id AND l.labelId = :labelId))
        ORDER BY m.receivedAtMillis
        """,
    )
    suspend fun forExport(accountId: String, labelId: String?): List<MessageEntity>

    @Query("UPDATE messages SET authResults = :value WHERE id = :id")
    suspend fun setAuthResults(id: String, value: String?)

    /** For providers whose headers only come with the body (Outlook); the learner picks it up after the next sync. */
    @Query("UPDATE messages SET autocrypt = :value WHERE id = :id")
    suspend fun setAutocrypt(id: String, value: String)

    @Query("UPDATE messages SET listUnsubscribe = :value, listUnsubscribePost = :post WHERE id = :id")
    suspend fun setUnsubscribe(id: String, value: String?, post: String?)

    @Query("SELECT messageId FROM message_labels WHERE messageId IN (:messageIds) AND labelId = :label")
    suspend fun idsWithLabel(messageIds: List<String>, label: String): List<String>

    /** Every label any message in the conversation has. */
    @Query("SELECT DISTINCT l.labelId FROM message_labels l JOIN messages m ON m.id = l.messageId WHERE m.threadId = :threadId")
    fun observeThreadLabels(threadId: String): Flow<List<String>>

    @Query("SELECT * FROM message_labels WHERE messageId IN (:messageIds)")
    suspend fun labelsOf(messageIds: List<String>): List<MessageLabelEntity>

    @Query("DELETE FROM message_labels WHERE messageId IN (:messageIds) AND labelId IN (:labels)")
    suspend fun removeLabels(messageIds: List<String>, labels: List<String>)

    /** Keeps the denormalised read/star columns in step with the label rows. */
    @Query(
        """
        UPDATE messages SET
            isRead = NOT EXISTS (SELECT 1 FROM message_labels l WHERE l.messageId = messages.id AND l.labelId = 'UNREAD'),
            isStarred = EXISTS (SELECT 1 FROM message_labels l WHERE l.messageId = messages.id AND l.labelId = 'STARRED')
        WHERE id IN (:messageIds)
        """,
    )
    suspend fun refreshFlags(messageIds: List<String>)

    /** Applies a label change locally (the optimistic half of a PendingOp). */
    @Transaction
    suspend fun applyLabelChange(messageIds: List<String>, add: Set<String>, remove: Set<String>) {
        if (messageIds.isEmpty()) return
        if (remove.isNotEmpty()) removeLabels(messageIds, remove.toList())
        if (add.isNotEmpty()) insertLabels(messageIds.flatMap { id -> add.map { MessageLabelEntity(id, it) } })
        refreshFlags(messageIds)
    }
}

@Dao
interface RulesDao {
    @Upsert
    suspend fun upsertSnooze(snooze: SnoozeEntity)

    @Query("SELECT * FROM snoozes WHERE state = 'PENDING' AND untilMillis <= :now")
    suspend fun dueSnoozes(now: Long): List<SnoozeEntity>

    @Query("SELECT * FROM snoozes WHERE threadId = :threadId")
    suspend fun snooze(threadId: String): SnoozeEntity?

    @Query("DELETE FROM snoozes WHERE threadId = :threadId")
    suspend fun deleteSnooze(threadId: String)

    @Query("SELECT * FROM senders WHERE address = :address")
    suspend fun sender(address: String): SenderEntity?

    @Query("SELECT * FROM senders WHERE address = :address")
    fun observeSender(address: String): Flow<SenderEntity?>

    @Upsert
    suspend fun upsertSender(sender: SenderEntity)

    @Query("INSERT OR IGNORE INTO senders(address, decision, automatic, vip) VALUES (:address, NULL, 1, 0)")
    suspend fun insertSenderIfAbsent(address: String)

    @Query("UPDATE senders SET decision = 'ALLOWED', automatic = 1 WHERE address = :address AND decision IS NULL")
    suspend fun allowIfUndecided(address: String)

    /**
     * Records an automatic "allowed" decision unless the user already decided something.
     * Also fills in senders that exist only because of a VIP flag or an unsubscribe (decision still null).
     * Two statements because minSdk 26's SQLite predates UPSERT.
     */
    @Transaction
    suspend fun allowAutomatically(address: String) {
        insertSenderIfAbsent(address)
        allowIfUndecided(address)
    }

    @Query("SELECT address FROM senders WHERE decision = 'BLOCKED'")
    suspend fun blockedAddresses(): List<String>

    /** Senders you made a decision about yourself (not the screener's automatic ones), for a backup. */
    @Query("SELECT * FROM senders WHERE automatic = 0 AND (decision IS NOT NULL OR vip = 1 OR unsubscribedAtMillis IS NOT NULL)")
    suspend fun chosenSenders(): List<SenderEntity>

    @Query("SELECT * FROM senders WHERE decision = 'BLOCKED' ORDER BY address")
    fun observeBlocked(): Flow<List<SenderEntity>>

    @Query("SELECT * FROM senders WHERE vip = 1 ORDER BY address")
    fun observeVips(): Flow<List<SenderEntity>>

    @Query("SELECT address FROM senders WHERE vip = 1")
    suspend fun vipAddresses(): List<String>

    @Query("SELECT address FROM senders WHERE decision = 'ALLOWED'")
    suspend fun allowedAddresses(): List<String>

    @Query("INSERT OR IGNORE INTO muted_threads(threadId) VALUES (:threadId)")
    suspend fun mute(threadId: String)

    @Query("DELETE FROM muted_threads WHERE threadId = :threadId")
    suspend fun unmute(threadId: String)

    @Query("SELECT EXISTS(SELECT 1 FROM muted_threads WHERE threadId = :threadId)")
    fun observeMuted(threadId: String): Flow<Boolean>

    @Query("SELECT threadId FROM muted_threads")
    suspend fun mutedThreads(): List<String>

    /** Every address you have sent mail to (To/Cc of SENT messages), raw header text to be parsed. */
    @Query(
        """
        SELECT m.toLine || ',' || m.ccLine FROM messages m
        JOIN message_labels l ON l.messageId = m.id WHERE l.labelId = 'SENT'
        """,
    )
    suspend fun sentRecipientLines(): List<String>

    /** Senders of INBOX mail, used to grandfather existing mail when the screener is switched on. */
    @Query(
        """
        SELECT DISTINCT lower(m.fromAddress) FROM messages m
        JOIN message_labels l ON l.messageId = m.id WHERE l.labelId = 'INBOX'
        """,
    )
    suspend fun inboxSenders(): List<String>
}

@Dao
interface AssistantDao {
    @Query("DELETE FROM assistant_items")
    suspend fun deleteAllItems()

    @Query("DELETE FROM assistant_processed")
    suspend fun deleteAllProcessed()

    /** Removes everything found in mail and the record of what was looked at. Your "don't show this" choices stay. */
    @Transaction
    suspend fun forgetEverything() {
        deleteAllItems()
        deleteAllProcessed()
    }

    @Query(
        """
        SELECT m.*, b.html AS html, b.plainText AS plainText FROM messages m
        JOIN message_bodies b ON b.messageId = m.id
        WHERE NOT EXISTS (SELECT 1 FROM assistant_processed p WHERE p.messageId = m.id)
        ORDER BY m.receivedAtMillis DESC
        LIMIT :limit
        """,
    )
    suspend fun pending(limit: Int): List<PendingAnalysis>

    /** IGNORE: re-analysis must never bring back an item the user dismissed. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertItems(items: List<AssistantItemEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun markProcessed(rows: List<AssistantProcessedEntity>)

    @Transaction
    suspend fun saveResults(items: List<AssistantItemEntity>, processed: List<AssistantProcessedEntity>) {
        insertItems(items)
        markProcessed(processed)
    }

    @Query("SELECT address || '|' || kind FROM assistant_suppressions")
    suspend fun suppressions(): List<String>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun suppress(s: AssistantSuppressionEntity)

    @Query("UPDATE assistant_items SET dismissed = 1 WHERE id = :id")
    suspend fun dismiss(id: String)

    @Query("UPDATE assistant_items SET dismissed = 1 WHERE lower(fromAddress) = :address AND kind = :kind")
    suspend fun dismissAllFrom(address: String, kind: String)

    @Query("SELECT * FROM assistant_items WHERE id = :id")
    suspend fun item(id: String): AssistantItemEntity?

    /**
     * The Today strip: upcoming events in the next [horizon] ms (or just past), plus recent items with no date.
     * Receipts are excluded: they're history, not something coming up.
     */
    @Query(
        """
        SELECT * FROM assistant_items
        WHERE dismissed = 0 AND kind != 'RECEIPT' AND (
            (eventAtMillis IS NOT NULL AND eventAtMillis BETWEEN :now - 43200000 AND :now + :horizon)
            OR (eventAtMillis IS NULL AND createdAtMillis > :now - 604800000)
        )
        ORDER BY COALESCE(eventAtMillis, createdAtMillis + 604800000)
        """,
    )
    fun observeToday(now: Long, horizon: Long): Flow<List<AssistantItemEntity>>

    @Query("SELECT * FROM assistant_items WHERE dismissed = 0 AND kind IN (:kinds) ORDER BY COALESCE(eventAtMillis, createdAtMillis) DESC")
    fun observeKinds(kinds: List<String>): Flow<List<AssistantItemEntity>>

    @Query("SELECT * FROM assistant_items WHERE dismissed = 0 AND threadId = :threadId ORDER BY createdAtMillis")
    fun observeThread(threadId: String): Flow<List<AssistantItemEntity>>
}

@Dao
interface FolderStateDao {
    @Query("SELECT * FROM folder_state WHERE accountId = :accountId AND folder = :folder")
    suspend fun get(accountId: String, folder: String): FolderStateEntity?

    @Upsert
    suspend fun upsert(state: FolderStateEntity)

    @Query("DELETE FROM folder_state WHERE accountId = :accountId")
    suspend fun clear(accountId: String)
}

@Dao
interface PendingOpDao {
    @Insert
    suspend fun insertOp(op: PendingOpEntity): Long

    @Insert
    suspend fun insertMessages(rows: List<PendingOpMessageEntity>)

    @Transaction
    suspend fun enqueue(op: PendingOpEntity, messageIds: List<String>): Long {
        val id = insertOp(op)
        insertMessages(messageIds.map { PendingOpMessageEntity(id, it) })
        return id
    }

    @Query("SELECT * FROM pending_ops WHERE accountId = :accountId ORDER BY id")
    suspend fun forAccount(accountId: String): List<PendingOpEntity>

    @Query("SELECT DISTINCT accountId FROM pending_ops")
    suspend fun accountsWithOps(): List<String>

    @Query("SELECT messageId FROM pending_op_messages WHERE opId = :opId")
    suspend fun messageIds(opId: Long): List<String>

    /** Messages with unconfirmed local edits; sync must not overwrite them. */
    @Query(
        """
        SELECT DISTINCT pm.messageId FROM pending_op_messages pm
        JOIN pending_ops o ON o.id = pm.opId WHERE o.accountId = :accountId
        """,
    )
    suspend fun pendingMessageIds(accountId: String): List<String>

    @Query("UPDATE pending_ops SET attempts = attempts + 1 WHERE id = :id")
    suspend fun incrementAttempts(id: Long)

    @Query("DELETE FROM pending_ops WHERE id = :id")
    suspend fun delete(id: Long)
}

@Dao
interface DraftDao {
    @Transaction
    @Query("SELECT * FROM drafts ORDER BY updatedAtMillis DESC")
    fun observeAll(): Flow<List<DraftWithAttachments>>

    @Transaction
    @Query("SELECT * FROM drafts WHERE id = :id")
    suspend fun get(id: String): DraftWithAttachments?

    @Upsert
    suspend fun upsert(draft: DraftEntity)

    @Insert
    suspend fun insertAttachment(attachment: DraftAttachmentEntity): Long

    @Query("DELETE FROM draft_attachments WHERE id = :id")
    suspend fun deleteAttachment(id: Long)

    @Query("DELETE FROM drafts WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM drafts WHERE accountId = :accountId")
    suspend fun forAccount(accountId: String): List<DraftEntity>

    /** Records the server copy. Returns 0 if the draft was deleted meanwhile (the caller then removes the copy). */
    @Query("UPDATE drafts SET remoteId = :remoteId, remoteVersion = :version, uploadedAtMillis = :uploadedAt WHERE id = :id")
    suspend fun setRemote(id: String, remoteId: String?, version: String?, uploadedAt: Long): Int

    @Query("DELETE FROM draft_attachments WHERE draftId = :draftId")
    suspend fun deleteAttachments(draftId: String)

    /** Atomic state transitions: each returns 1 if it happened, 0 if the draft was in another state. */
    @Query("UPDATE drafts SET status = 'QUEUED', sendAtMillis = :sendAt, error = NULL, updatedAtMillis = :now WHERE id = :id AND status IN ('DRAFT', 'FAILED')")
    suspend fun markQueued(id: String, sendAt: Long, now: Long): Int

    @Query("UPDATE drafts SET status = 'SCHEDULED', sendAtMillis = :sendAt, error = NULL, updatedAtMillis = :now WHERE id = :id AND status IN ('DRAFT', 'FAILED')")
    suspend fun markScheduled(id: String, sendAt: Long, now: Long): Int

    @Query("UPDATE drafts SET status = 'DRAFT', sendAtMillis = NULL WHERE id = :id AND status = 'SCHEDULED'")
    suspend fun cancelScheduled(id: String): Int

    @Query("UPDATE drafts SET status = 'SENDING' WHERE id = :id AND status IN ('QUEUED', 'SCHEDULED')")
    suspend fun markSending(id: String): Int

    @Query("UPDATE drafts SET status = 'DRAFT', sendAtMillis = NULL WHERE id = :id AND status = 'QUEUED'")
    suspend fun cancelQueued(id: String): Int

    @Query("SELECT id FROM drafts WHERE status = :status")
    suspend fun idsWithStatus(status: String): List<String>

    /** A send that was stopped part-way becomes a failed one; other states are left alone. */
    @Query("UPDATE drafts SET status = 'FAILED', error = :error WHERE id = :id AND status = 'SENDING'")
    suspend fun interrupted(id: String, error: String)

    @Query("UPDATE drafts SET status = :status, error = :error WHERE id = :id")
    suspend fun setStatus(id: String, status: String, error: String?)
}

@Dao
interface SortRuleDao {
    @Query("SELECT * FROM sort_rules ORDER BY position, createdAtMillis")
    fun observeAll(): Flow<List<SortRuleEntity>>

    @Query("SELECT * FROM sort_rules ORDER BY position, createdAtMillis")
    suspend fun all(): List<SortRuleEntity>

    @Upsert
    suspend fun upsert(rule: SortRuleEntity)

    @Query("DELETE FROM sort_rules WHERE id = :id")
    suspend fun delete(id: String)

    @Query("UPDATE sort_rules SET enabled = :enabled WHERE id = :id")
    suspend fun setEnabled(id: String, enabled: Boolean)

    @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM sort_rules")
    suspend fun nextPosition(): Int

    @Query("DELETE FROM sort_rules WHERE accountId = :accountId")
    suspend fun deleteForAccount(accountId: String)

    @Query("SELECT messageId FROM sort_rule_done WHERE messageId IN (:ids)")
    suspend fun done(ids: List<String>): List<String>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun markDone(done: List<SortRuleDoneEntity>)

    /** Forgets old marks; the rules only look at recent mail anyway. */
    @Query("DELETE FROM sort_rule_done WHERE atMillis < :before")
    suspend fun forgetDoneBefore(before: Long)

    /** Every message in the inbox, newest first, for running rules on mail you already have. */
    @Query(
        """
        SELECT m.* FROM messages m JOIN message_labels l ON l.messageId = m.id
        WHERE l.labelId = 'INBOX' ORDER BY m.receivedAtMillis DESC
        """,
    )
    suspend fun inbox(): List<MessageEntity>
}

@Dao
interface AddressBookDao {
    @Query("SELECT * FROM address_books ORDER BY displayName")
    fun observe(): Flow<List<AddressBookEntity>>

    @Query("SELECT * FROM address_books")
    suspend fun all(): List<AddressBookEntity>

    @Query("SELECT * FROM address_books WHERE id = :id")
    suspend fun get(id: String): AddressBookEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(book: AddressBookEntity): Long

    @Query("DELETE FROM address_books WHERE id = :id")
    suspend fun delete(id: String)

    @Query("UPDATE address_books SET lastSyncAtMillis = :at, lastError = :error WHERE id = :id")
    suspend fun synced(id: String, at: Long, error: String?)

    @Query("SELECT url, etag FROM address_book_cards WHERE bookId = :bookId")
    suspend fun etags(bookId: String): List<CardTag>

    @Upsert
    suspend fun upsertCards(cards: List<AddressBookCardEntity>)

    @Query("DELETE FROM address_book_cards WHERE bookId = :bookId AND url IN (:urls)")
    suspend fun deleteCards(bookId: String, urls: List<String>)

    @Query("SELECT name, emails FROM address_book_cards")
    suspend fun everyone(): List<CardPeople>

    @Query("SELECT bookId, COUNT(*) AS count FROM address_book_cards GROUP BY bookId")
    fun observeCounts(): Flow<List<BookCount>>
}

data class CardTag(val url: String, val etag: String?)

data class CardPeople(val name: String?, val emails: String)

data class BookCount(val bookId: String, val count: Int)

@Dao
interface MaskedDao {
    @Query("SELECT * FROM masked_services ORDER BY label")
    fun observeServices(): Flow<List<MaskedServiceEntity>>

    @Query("SELECT * FROM masked_services")
    suspend fun services(): List<MaskedServiceEntity>

    @Query("SELECT * FROM masked_services WHERE id = :id")
    suspend fun service(id: String): MaskedServiceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertService(service: MaskedServiceEntity)

    @Query("DELETE FROM masked_services WHERE id = :id")
    suspend fun deleteService(id: String)

    @Query("UPDATE masked_services SET lastRefreshAtMillis = :at, lastError = :error WHERE id = :id")
    suspend fun refreshed(id: String, at: Long, error: String?)

    @Query("SELECT * FROM masked_addresses ORDER BY createdAtMillis DESC")
    fun observeAddresses(): Flow<List<MaskedAddressEntity>>

    @Query("SELECT * FROM masked_addresses WHERE email IN (:emails)")
    suspend fun withEmails(emails: List<String>): List<MaskedAddressEntity>

    @Query("SELECT * FROM masked_addresses WHERE email IN (:emails)")
    fun observeWithEmails(emails: List<String>): Flow<List<MaskedAddressEntity>>

    @Upsert
    suspend fun upsertAddresses(addresses: List<MaskedAddressEntity>)

    @Query("DELETE FROM masked_addresses WHERE serviceId = :serviceId")
    suspend fun clearService(serviceId: String)

    @Query("DELETE FROM masked_addresses WHERE serviceId = :serviceId AND remoteId = :remoteId")
    suspend fun deleteAddress(serviceId: String, remoteId: String)

    @Query("UPDATE masked_addresses SET enabled = :enabled WHERE serviceId = :serviceId AND remoteId = :remoteId")
    suspend fun setEnabled(serviceId: String, remoteId: String, enabled: Boolean)

    /** A whole refresh: what the service has now replaces what was kept. */
    @Transaction
    suspend fun replaceService(serviceId: String, addresses: List<MaskedAddressEntity>) {
        clearService(serviceId)
        addresses.chunked(SQL_CHUNK).forEach { upsertAddresses(it) }
    }

    private companion object {
        const val SQL_CHUNK = 500
    }
}

@Dao
interface FollowUpDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(followUp: FollowUpEntity)

    @Query("SELECT * FROM follow_ups ORDER BY dueAtMillis")
    suspend fun all(): List<FollowUpEntity>

    @Query("DELETE FROM follow_ups WHERE messageIdHeader = :messageIdHeader")
    suspend fun delete(messageIdHeader: String)

    @Query("DELETE FROM follow_ups")
    suspend fun deleteAll()

    /**
     * Whether someone other than you ([own] addresses, lower case) wrote after [sentAt] in the conversation of the
     * message with [messageIdHeader], or in reply to it.
     */
    @Query(
        """
        SELECT EXISTS(
            SELECT 1 FROM messages m
            WHERE m.accountId = :accountId AND m.receivedAtMillis > :sentAt AND lower(m.fromAddress) NOT IN (:own)
              AND (instr(COALESCE(m.referencesHeader, ''), :messageIdHeader) > 0
                   OR m.threadId IN (SELECT s.threadId FROM messages s WHERE s.accountId = :accountId AND s.messageIdHeader = :messageIdHeader))
        )
        """,
    )
    suspend fun hasReply(accountId: String, messageIdHeader: String, sentAt: Long, own: List<String>): Boolean

    /** The conversation the sent message is in, once its copy in Sent has synced. */
    @Query("SELECT threadId FROM messages WHERE accountId = :accountId AND messageIdHeader = :messageIdHeader LIMIT 1")
    suspend fun threadOf(accountId: String, messageIdHeader: String): String?
}

@Dao
interface TranslationDao {
    @Query("SELECT text FROM translations WHERE `key` = :key")
    suspend fun get(key: String): String?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(translation: TranslationEntity)

    /** Keeps the newest [keep], and nothing older than [olderThanMillis]. */
    @Query(
        "DELETE FROM translations WHERE createdAtMillis < :olderThanMillis OR `key` NOT IN " +
            "(SELECT `key` FROM translations ORDER BY createdAtMillis DESC LIMIT :keep)",
    )
    suspend fun trim(keep: Int, olderThanMillis: Long)

    @Query("DELETE FROM translations")
    suspend fun clear()
}

package io.github.gprot42.trupost.core.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.dao.PendingOpDao
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.PendingOpEntity
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.model.ThreadId
import io.github.gprot42.trupost.core.sync.PendingOp
import io.github.gprot42.trupost.core.sync.PermanentFailureException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

enum class UndoKind { ARCHIVED, DELETED, SNOOZED, MUTED, BLOCKED, MOVED, SPAM, NOT_SPAM }

/**
 * What an action applies to: whole conversations, single messages, or both. Single messages are used when
 * "group into conversations" is off, where each message is its own row.
 */
data class MailSelection(val threads: List<ThreadId> = emptyList(), val messages: List<MessageId> = emptyList()) {
    val size: Int get() = threads.size + messages.size
    val isEmpty: Boolean get() = size == 0
}

/** The most recent reversible action, shown as an "Undo" snackbar on whatever screen is visible. */
data class UndoableAction(val id: Long, val kind: UndoKind, val threadCount: Int, val undo: suspend () -> Unit)

@Singleton
class UndoCenter @Inject constructor() {
    private val ids = AtomicLong()
    private val _current = MutableStateFlow<UndoableAction?>(null)
    val current: StateFlow<UndoableAction?> = _current.asStateFlow()

    fun post(kind: UndoKind, threadCount: Int, undo: suspend () -> Unit) {
        _current.value = UndoableAction(ids.incrementAndGet(), kind, threadCount, undo)
    }

    fun dismiss(id: Long) {
        if (_current.value?.id == id) _current.value = null
    }
}

/**
 * User actions on mail. Each one changes the local database immediately (so the UI responds at once)
 * and queues the same change for the server. [OpsRunner] pushes the queue in order.
 */
@Singleton
class MailActions @Inject constructor(
    private val messageDao: MessageDao,
    private val pendingOpDao: PendingOpDao,
    private val ops: OpsScheduler,
    private val undo: UndoCenter,
) {
    suspend fun archive(threadIds: List<ThreadId>) = archive(MailSelection(threadIds))

    suspend fun archive(selection: MailSelection) {
        val messages = messagesOf(selection)
        val affected = messages.labelled(SystemLabels.INBOX)
        change(affected, remove = setOf(SystemLabels.INBOX))
        undo.post(UndoKind.ARCHIVED, selection.size) { change(affected, add = setOf(SystemLabels.INBOX)) }
    }

    suspend fun trash(threadIds: List<ThreadId>) = trash(MailSelection(threadIds))

    suspend fun trash(selection: MailSelection) {
        // Undo brings back only what this took away, not what was in Trash before.
        val messages = notInTrash(messagesOf(selection))
        if (messages.isEmpty()) return
        trashMessages(messages)
        undo.post(UndoKind.DELETED, selection.size) { untrashMessages(messages) }
    }

    /**
     * Files conversations in [target]: INBOX, ARCHIVE, SPAM, a folder (`folder:…`) or a Gmail label (which also
     * leaves the inbox, as Gmail's own "Move to" does). Each message loses where it was filed and gains [target];
     * messages only in Sent, and deleted ones in a conversation that is otherwise not, stay put. A conversation that
     * is wholly in Trash is taken out of it first. Undoable.
     */
    suspend fun moveTo(threadIds: List<ThreadId>, target: String) = moveTo(MailSelection(threadIds), target)

    suspend fun moveTo(selection: MailSelection, target: String) {
        val messages = messagesOf(selection)
        val deleted = messages.labelled(SystemLabels.TRASH).takeIf { it.size == messages.size }.orEmpty()
        untrashMessages(deleted)
        val labels = messages.map { it.id }.chunked(SQL_CHUNK).flatMap { messageDao.labelsOf(it) }
            .groupBy({ it.messageId }, { it.labelId })
        val moves = MovePlan.plan(messages.map { it.id to labels[it.id].orEmpty().toSet() }, target)
        if (moves.isEmpty() && deleted.isEmpty()) return
        val byId = messages.associateBy { it.id }
        for (group in moves) change(group.messageIds.mapNotNull(byId::get), add = group.add, remove = group.remove)
        val kind = when (target) {
            SystemLabels.SPAM -> UndoKind.SPAM
            SystemLabels.INBOX -> if (moves.any { SystemLabels.SPAM in it.remove }) UndoKind.NOT_SPAM else UndoKind.MOVED
            SystemLabels.ARCHIVE -> UndoKind.ARCHIVED
            else -> UndoKind.MOVED
        }
        undo.post(kind, selection.size) {
            for (group in moves) change(group.messageIds.mapNotNull(byId::get), add = group.remove, remove = group.add)
            trashMessages(deleted)
        }
    }

    /** Gmail labels: add or remove one without moving anything. */
    suspend fun setLabel(threadIds: List<ThreadId>, labelId: String, on: Boolean) = setLabel(MailSelection(threadIds), labelId, on)

    suspend fun setLabel(selection: MailSelection, labelId: String, on: Boolean) {
        val messages = messagesOf(selection).filter { on != (labelId in messageDao.labelsOf(listOf(it.id)).map { l -> l.labelId }) }
        if (on) change(messages, add = setOf(labelId)) else change(messages, remove = setOf(labelId))
    }

    suspend fun setRead(threadIds: List<ThreadId>, read: Boolean) = setRead(MailSelection(threadIds), read)

    suspend fun setRead(selection: MailSelection, read: Boolean) {
        val messages = messagesOf(selection).filter { it.isRead != read }
        if (read) change(messages, remove = setOf(SystemLabels.UNREAD)) else change(messages, add = setOf(SystemLabels.UNREAD))
    }

    /** Marks only the newest message unread, like other clients: the thread shows as unread again. */
    suspend fun markThreadUnread(threadId: ThreadId) {
        val latest = messagesOf(listOf(threadId)).maxByOrNull { it.receivedAtMillis } ?: return
        change(listOf(latest), add = setOf(SystemLabels.UNREAD))
    }

    suspend fun setStarred(messageId: MessageId, starred: Boolean) {
        val message = messageDao.get(messageId.value) ?: return
        if (starred) change(listOf(message), add = setOf(SystemLabels.STARRED)) else change(listOf(message), remove = setOf(SystemLabels.STARRED))
    }

    // --- Building blocks for rules (snooze, mute, block): no undo snackbar of their own. ---

    /** Removes INBOX from these threads; returns the messages that had it, so the change can be reverted. */
    suspend fun archiveQuietly(threadIds: List<ThreadId>): List<MessageEntity> {
        val messages = messagesOf(threadIds)
        val affected = messages.labelled(SystemLabels.INBOX)
        change(affected, remove = setOf(SystemLabels.INBOX))
        return affected
    }

    suspend fun restoreToInbox(messages: List<MessageEntity>) = change(messages, add = setOf(SystemLabels.INBOX))

    /**
     * Puts conversations back in the inbox, except what was deleted or reported as spam meanwhile and, unless
     * [fromFolders], what was filed in a folder. Returns whether there was anything to put back.
     */
    suspend fun restoreThreadsToInbox(threadIds: List<ThreadId>, fromFolders: Boolean = true): Boolean {
        val messages = messagesOf(threadIds).filter { m ->
            val labels = messageDao.labelsOf(listOf(m.id)).map { it.labelId }
            // Inbound messages only: your own sent replies never had INBOX.
            labels.none { it in NotForInbox } && (fromFolders || labels.none { it.startsWith(SystemLabels.FOLDER_PREFIX) })
        }
        change(messages, add = setOf(SystemLabels.INBOX))
        return messages.isNotEmpty()
    }

    /** Of [messages], those not already deleted. */
    suspend fun notInTrash(messages: List<MessageEntity>): List<MessageEntity> = messages - messages.labelled(SystemLabels.TRASH).toSet()

    private suspend fun List<MessageEntity>.labelled(label: String): List<MessageEntity> {
        val ids = map { it.id }.chunked(SQL_CHUNK).flatMap { messageDao.idsWithLabel(it, label) }.toSet()
        return filter { it.id in ids }
    }

    suspend fun trashMessagesQuietly(messages: List<MessageEntity>) = trashMessages(messages)

    /** [moveTo] for individual messages, without an undo snackbar: for rules running after a sync. */
    suspend fun moveMessagesQuietly(messages: List<MessageEntity>, target: String) {
        val labels = messages.map { it.id }.chunked(SQL_CHUNK).flatMap { messageDao.labelsOf(it) }.groupBy({ it.messageId }, { it.labelId })
        val byId = messages.associateBy { it.id }
        for (group in MovePlan.plan(messages.map { it.id to labels[it.id].orEmpty().toSet() }, target)) {
            change(group.messageIds.mapNotNull(byId::get), add = group.add, remove = group.remove)
        }
    }

    /** Adds and removes labels (including UNREAD and STARRED) on individual messages, without an undo snackbar. */
    suspend fun changeMessagesQuietly(messages: List<MessageEntity>, add: Set<String> = emptySet(), remove: Set<String> = emptySet()) =
        change(messages, add, remove)

    suspend fun untrashMessagesQuietly(messages: List<MessageEntity>) = untrashMessages(messages)

    private suspend fun messagesOf(selection: MailSelection) = messagesOf(selection.threads) +
        selection.messages.map { it.value }.chunked(SQL_CHUNK).flatMap { messageDao.getMany(it) }

    private suspend fun messagesOf(threadIds: List<ThreadId>) =
        threadIds.map { it.value }.chunked(SQL_CHUNK).flatMap { messageDao.messagesInThreads(it) }

    private suspend fun change(messages: List<MessageEntity>, add: Set<String> = emptySet(), remove: Set<String> = emptySet()) {
        enqueue(messages, KIND_MODIFY, add, remove) { ids -> messageDao.applyLabelChange(ids, add, remove) }
    }

    private suspend fun trashMessages(messages: List<MessageEntity>) =
        enqueue(messages, KIND_TRASH) { ids -> messageDao.applyLabelChange(ids, add = setOf(SystemLabels.TRASH), remove = emptySet()) }

    private suspend fun untrashMessages(messages: List<MessageEntity>) =
        enqueue(messages, KIND_UNTRASH) { ids -> messageDao.applyLabelChange(ids, add = emptySet(), remove = setOf(SystemLabels.TRASH)) }

    private suspend fun enqueue(
        messages: List<MessageEntity>,
        kind: String,
        add: Set<String> = emptySet(),
        remove: Set<String> = emptySet(),
        applyLocally: suspend (List<String>) -> Unit,
    ) {
        if (messages.isEmpty()) return
        val now = System.currentTimeMillis()
        messages.groupBy { it.accountId }.forEach { (accountId, group) ->
            group.map { it.id }.chunked(SQL_CHUNK).forEach { ids ->
                // Queued first: if the app is stopped in between, the server still gets the change and sync brings it
                // back. The other way round, the change would show here until the next sync quietly undid it.
                pendingOpDao.enqueue(
                    PendingOpEntity(
                        accountId = accountId,
                        kind = kind,
                        addLabels = add.joinToString(","),
                        removeLabels = remove.joinToString(","),
                        createdAtMillis = now,
                    ),
                    ids,
                )
                applyLocally(ids)
            }
        }
        ops.schedule()
    }

    companion object {
        const val KIND_MODIFY = "MODIFY"
        const val KIND_TRASH = "TRASH"
        const val KIND_UNTRASH = "UNTRASH"
        private const val SQL_CHUNK = 200
        private val NotForInbox = setOf(SystemLabels.SENT, SystemLabels.TRASH, SystemLabels.SPAM)
    }
}

/** Pushes queued operations to the server, oldest first, stopping at the first transient failure. */
@Singleton
class OpsRunner @Inject constructor(
    private val pendingOpDao: PendingOpDao,
    private val accountDao: AccountDao,
    private val engines: EngineRegistry,
) {
    /** One run per account at a time: a sync and the queue's own job would otherwise send the same change twice. */
    private val running = ConcurrentHashMap<String, Mutex>()

    /** @return true if something should be retried later. */
    suspend fun drainAll(): Boolean = pendingOpDao.accountsWithOps().map { drain(it) }.any { it }

    suspend fun drain(accountId: String): Boolean = running.getOrPut(accountId) { Mutex() }.withLock { push(accountId) }

    private suspend fun push(accountId: String): Boolean {
        val account = accountDao.get(accountId)?.toModel()
        if (account == null) {
            pendingOpDao.forAccount(accountId).forEach { pendingOpDao.delete(it.id) } // account removed
            return false
        }
        if (account.needsReauth) return false
        val engine = engines.forAccount(account)
        for (op in pendingOpDao.forAccount(accountId)) {
            val ids = pendingOpDao.messageIds(op.id).map(::MessageId)
            val model = when (op.kind) {
                MailActions.KIND_TRASH -> PendingOp.Trash(ids)
                MailActions.KIND_UNTRASH -> PendingOp.Untrash(ids)
                else -> PendingOp.Modify(ids, op.addLabels.toLabelSet(), op.removeLabels.toLabelSet())
            }
            try {
                engine.apply(account, model)
                pendingOpDao.delete(op.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: PermanentFailureException) {
                MailLog.w(TAG, "dropping op ${op.kind}", e)
                pendingOpDao.delete(op.id)
            } catch (e: ReauthRequiredException) {
                accountDao.setNeedsReauth(accountId, true)
                return false
            } catch (e: Exception) {
                // Keep order: later ops may depend on this one (e.g. archive then undo).
                MailLog.w(TAG, "op failed, will retry", e)
                pendingOpDao.incrementAttempts(op.id)
                return true
            }
        }
        return false
    }

    private fun String.toLabelSet() = split(',').filter { it.isNotBlank() }.toSet()

    private companion object {
        const val TAG = "OpsRunner"
    }
}

@Singleton
class OpsScheduler @Inject constructor(@ApplicationContext context: Context) {
    private val workManager = WorkManager.getInstance(context).also {
        // Earlier builds queued this with a network constraint that can wait forever; retire it.
        it.cancelUniqueWork("pending-ops")
    }

    fun schedule() {
        // No network constraint (see SyncScheduler.syncNow): try now, back off on failure.
        val request = OneTimeWorkRequestBuilder<OpsWorker>()
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
            .build()
        // APPEND_OR_REPLACE: ops queued while a drain is running get their own run after it.
        workManager.enqueueUniqueWork("pending-ops-v2", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }
}

@HiltWorker
class OpsWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val runner: OpsRunner,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = if (runner.drainAll()) Result.retry() else Result.success()
}

/** Works out a move as label changes, grouped so messages needing the same change go together. Pure, for tests. */
object MovePlan {
    data class Group(val messageIds: List<String>, val add: Set<String>, val remove: Set<String>)

    fun plan(messages: List<Pair<String, Set<String>>>, target: String): List<Group> = messages
        .filter { (_, labels) -> SystemLabels.TRASH !in labels }
        // Sent-only messages (your replies) aren't filed anywhere else; moving them would empty Sent.
        .filterNot { (_, labels) -> SystemLabels.SENT in labels && labels.none(SystemLabels::isLocation) }
        .map { (id, labels) ->
            val remove = labels.filter(SystemLabels::isLocation).toSet() - target
            Triple(id, if (target in labels) emptySet() else setOf(target), remove)
        }
        .filter { (_, add, remove) -> add.isNotEmpty() || remove.isNotEmpty() }
        .groupBy({ it.second to it.third }, { it.first })
        .map { (change, ids) -> Group(ids, change.first, change.second) }
}

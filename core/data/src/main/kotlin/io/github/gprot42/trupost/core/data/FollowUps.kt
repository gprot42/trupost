package io.github.gprot42.trupost.core.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.Binds
import dagger.Module
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.FollowUpDao
import io.github.gprot42.trupost.core.database.entity.FollowUpEntity
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.model.ThreadId
import io.github.gprot42.trupost.core.sync.SyncCompanion
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * "Remind me if nobody replies by Friday": if nobody else has written in a sent message's conversation by then,
 * a notification opens it, and the other side's earlier messages in it come back to the inbox. (Your own sent copy
 * stays in Sent: moving it would take it out of Sent on IMAP and Outlook.) A reply cancels the reminder quietly.
 * Checked at the time you chose and with every sync. Everything happens on the phone; nothing is set on the server.
 */
@Singleton
class FollowUps @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: FollowUpDao,
    private val accountDao: AccountDao,
    private val actions: MailActions,
    private val notifier: Notifier,
    private val settings: SettingsRepository,
) : SyncCompanion {
    /** After a message with a reminder was sent. */
    suspend fun sent(accountId: String, messageIdHeader: String, subject: String, dueAtMillis: Long, now: Long = System.currentTimeMillis()) {
        if (!settings.current().followUpReminders) return
        dao.insert(FollowUpEntity(messageIdHeader, accountId, subject, sentAtMillis = now, dueAtMillis = dueAtMillis))
        val request = OneTimeWorkRequestBuilder<FollowUpWorker>()
            .setInitialDelay((dueAtMillis - now).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork("follow-up-$dueAtMillis", ExistingWorkPolicy.KEEP, request)
    }

    /** Switching the feature off drops every reminder still waiting. */
    suspend fun cancelAll() = dao.deleteAll()

    /** With every sync, and at each reminder's time: replies cancel reminders; due ones without a reply fire. */
    override suspend fun run() = check()

    suspend fun check(now: Long = System.currentTimeMillis()) {
        val waiting = dao.all()
        if (waiting.isEmpty()) return
        val own = accountDao.getAll().map { it.toModel() }.flatMap { a -> listOf(a.email) + a.aliases.map { it.address } }.map { it.lowercase() }
        for (f in waiting) {
            when {
                dao.hasReply(f.accountId, f.messageIdHeader, f.sentAtMillis, own) -> dao.delete(f.messageIdHeader)
                f.dueAtMillis <= now -> {
                    val thread = dao.threadOf(f.accountId, f.messageIdHeader)?.let(::ThreadId)
                    thread?.let { actions.restoreThreadsToInbox(listOf(it)) }
                    notifier.notifyNoReply(thread, f.subject)
                    dao.delete(f.messageIdHeader)
                }
            }
        }
    }
}

@HiltWorker
class FollowUpWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val syncScheduler: SyncScheduler,
) : CoroutineWorker(context, params) {
    /** Fetches new mail first, so a reply that has just arrived counts; the check runs with that sync. */
    override suspend fun doWork(): Result {
        syncScheduler.syncNow()
        return Result.success()
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class FollowUpsModule {
    @Binds
    @IntoSet
    abstract fun companion(followUps: FollowUps): SyncCompanion
}

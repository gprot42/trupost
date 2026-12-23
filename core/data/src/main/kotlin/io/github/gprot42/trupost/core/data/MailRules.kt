package io.github.gprot42.trupost.core.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.dao.RulesDao
import io.github.gprot42.trupost.core.database.entity.SenderEntity
import io.github.gprot42.trupost.core.database.entity.SnoozeEntity
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.OutgoingMessage
import io.github.gprot42.trupost.core.model.ThreadId
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import io.github.gprot42.trupost.core.common.NetworkRoute

/** What the user decided about one sender. */
data class SenderPrefs(val address: String, val blocked: Boolean, val allowed: Boolean, val vip: Boolean, val unsubscribed: Boolean)

private fun SenderEntity.toPrefs() = SenderPrefs(
    address = address,
    blocked = decision == SenderEntity.BLOCKED,
    allowed = decision == SenderEntity.ALLOWED,
    vip = vip,
    unsubscribed = unsubscribedAtMillis != null,
)

/**
 * Snooze, mute, block, screener and VIP rules. All of them are applied on this device:
 * actions are queued to the server like any archive/trash, and [afterSync] re-applies them to new mail.
 */
@Singleton
class MailRules @Inject constructor(
    @ApplicationContext private val context: Context,
    private val rulesDao: RulesDao,
    private val messageDao: MessageDao,
    private val actions: MailActions,
    private val undo: UndoCenter,
    private val settings: SettingsRepository,
    private val sortRules: SortRules,
    /** Blocked senders are blocked on each account's server too, where it can. */
    private val serverBlocks: ServerBlocklist,
) {
    private val workManager = WorkManager.getInstance(context)

    // ---- Snooze ----

    suspend fun snooze(threadId: ThreadId, untilMillis: Long) {
        val accountId = messageDao.getThread(threadId.value).firstOrNull()?.accountId ?: return
        val archived = actions.archiveQuietly(listOf(threadId))
        rulesDao.upsertSnooze(SnoozeEntity(threadId.value, accountId, untilMillis))
        scheduleWake(untilMillis)
        undo.post(UndoKind.SNOOZED, 1) {
            rulesDao.deleteSnooze(threadId.value)
            actions.restoreToInbox(archived)
        }
    }

    suspend fun unsnooze(threadId: ThreadId) {
        rulesDao.deleteSnooze(threadId.value)
        actions.restoreThreadsToInbox(listOf(threadId))
    }

    /** Brings back every snooze that is due, and returns those that came back. Safe to call often (sync calls it as a catch-up). */
    suspend fun wakeDue(now: Long = System.currentTimeMillis()): List<SnoozeEntity> {
        val due = rulesDao.dueSnoozes(now)
        return due.filter { s ->
            val back = actions.restoreThreadsToInbox(listOf(ThreadId(s.threadId)), fromFolders = false)
            // Deleted, reported as spam or filed while it was snoozed: it stays where you put it.
            if (back) rulesDao.upsertSnooze(s.copy(state = SnoozeEntity.STATE_WOKEN, wokeAtMillis = now)) else rulesDao.deleteSnooze(s.threadId)
            back
        }
    }

    private fun scheduleWake(atMillis: Long) {
        val delay = (atMillis - System.currentTimeMillis()).coerceAtLeast(0)
        val request = OneTimeWorkRequestBuilder<SnoozeWorker>().setInitialDelay(delay, TimeUnit.MILLISECONDS).build()
        // One job per wake-up time; each run wakes everything that's due.
        workManager.enqueueUniqueWork("snooze-$atMillis", ExistingWorkPolicy.KEEP, request)
    }

    // ---- Mute ----

    fun observeMuted(threadId: ThreadId): Flow<Boolean> = rulesDao.observeMuted(threadId.value)

    suspend fun mute(threadId: ThreadId) {
        rulesDao.mute(threadId.value)
        val archived = actions.archiveQuietly(listOf(threadId))
        undo.post(UndoKind.MUTED, 1) {
            rulesDao.unmute(threadId.value)
            actions.restoreToInbox(archived)
        }
    }

    suspend fun unmute(threadId: ThreadId) = rulesDao.unmute(threadId.value)

    // ---- Senders: block, allow (screener), VIP ----

    fun observeSender(address: String): Flow<SenderPrefs?> = rulesDao.observeSender(address.lowercase()).map { it?.toPrefs() }
    fun observeBlocked(): Flow<List<SenderPrefs>> = rulesDao.observeBlocked().map { l -> l.map { it.toPrefs() } }
    fun observeVips(): Flow<List<SenderPrefs>> = rulesDao.observeVips().map { l -> l.map { it.toPrefs() } }

    /** Blocks a sender and moves everything they sent to Trash (undoable). */
    suspend fun block(address: String) {
        val a = address.lowercase()
        val previous = rulesDao.sender(a)
        rulesDao.upsertSender((previous ?: SenderEntity(a)).copy(decision = SenderEntity.BLOCKED, automatic = false))
        val theirs = actions.notInTrash(messageDao.fromSender(a))
        actions.trashMessagesQuietly(theirs)
        serverBlocks.changed()
        undo.post(UndoKind.BLOCKED, theirs.map { it.threadId }.distinct().size.coerceAtLeast(1)) {
            rulesDao.upsertSender(previous ?: SenderEntity(a))
            actions.untrashMessagesQuietly(theirs)
            serverBlocks.changed()
        }
    }

    suspend fun unblock(address: String) {
        val a = address.lowercase()
        rulesDao.sender(a)?.let { rulesDao.upsertSender(it.copy(decision = null)) }
        serverBlocks.changed()
    }

    /** Screener: let this sender into the inbox from now on. */
    suspend fun allow(address: String) {
        val a = address.lowercase()
        rulesDao.upsertSender((rulesDao.sender(a) ?: SenderEntity(a)).copy(decision = SenderEntity.ALLOWED, automatic = false))
    }

    suspend fun setVip(address: String, vip: Boolean) {
        val a = address.lowercase()
        rulesDao.upsertSender((rulesDao.sender(a) ?: SenderEntity(a)).copy(vip = vip))
    }

    /**
     * Turning the screener on would otherwise hide your whole inbox. Everyone already in it,
     * and everyone you have written to, is allowed automatically.
     */
    suspend fun enableScreener() {
        rulesDao.inboxSenders().forEach { rulesDao.allowAutomatically(it) }
        learnFromSentMail()
        settings.setScreenerEnabled(true)
    }

    suspend fun disableScreener() = settings.setScreenerEnabled(false)

    // ---- After every sync ----

    /** Returns the snoozed conversations that came back, to be notified. */
    suspend fun afterSync(): List<SnoozeEntity> {
        learnFromSentMail()
        val blocked = rulesDao.blockedAddresses().toSet()
        val muted = rulesDao.mutedThreads().toSet()
        if (blocked.isNotEmpty() || muted.isNotEmpty()) {
            val inbox = messageDao.inboxAfter(System.currentTimeMillis() - RECENT_WINDOW_MS)
            val fromBlocked = inbox.filter { it.fromAddress.lowercase() in blocked }
            if (fromBlocked.isNotEmpty()) actions.trashMessagesQuietly(fromBlocked)
            val inMuted = inbox.filter { it.threadId in muted && it.fromAddress.lowercase() !in blocked }.map { ThreadId(it.threadId) }.distinct()
            if (inMuted.isNotEmpty()) actions.archiveQuietly(inMuted)
        }
        // Your own rules, after blocking and muting have taken what they take.
        runCatching { sortRules.afterSync() }.onFailure { MailLog.w("MailRules", "sorting rules failed", it) }
        return wakeDue()
    }

    /** Anyone you have written to passes the screener. */
    private suspend fun learnFromSentMail() {
        rulesDao.sentRecipientLines()
            .flatMap { EmailAddress.parseList(it) }
            .map { it.address.lowercase() }
            .toSet()
            .forEach { rulesDao.allowAutomatically(it) }
    }

    private companion object {
        const val RECENT_WINDOW_MS = 31L * 24 * 60 * 60 * 1000
    }
}

@HiltWorker
class SnoozeWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val rules: MailRules,
    private val notifier: Notifier,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val woken = rules.wakeDue()
        if (woken.isNotEmpty()) notifier.notifySnoozeReturned(woken.map { ThreadId(it.threadId) })
        return Result.success()
    }
}

/** Carries out an unsubscribe. One-click and email happen in the background; a web page is returned for the UI to open. */
@Singleton
class Unsubscriber @Inject constructor(
    private val rulesDao: RulesDao,
    private val accountDao: AccountDao,
    private val engines: EngineRegistry,
) {
    private val http = OkHttpClient.Builder()
        .proxySelector(NetworkRoute.proxySelector)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false) // a one-click endpoint must answer directly; don't follow it somewhere else
        .build()

    sealed interface Outcome {
        data object Done : Outcome
        data class OpenPage(val url: String) : Outcome
        data object Failed : Outcome
    }

    suspend fun unsubscribe(sender: String, accountId: String, options: UnsubscribeOptions): Outcome = withContext(Dispatchers.IO) {
        val outcome = when (options.best) {
            UnsubscribeOptions.Method.ONE_CLICK -> oneClick(checkNotNull(options.oneClickUrl))
            UnsubscribeOptions.Method.EMAIL -> email(accountId, checkNotNull(options.mailto))
            UnsubscribeOptions.Method.WEB -> Outcome.OpenPage(checkNotNull(options.webUrl))
            null -> Outcome.Failed
        }
        if (outcome !is Outcome.Failed) markUnsubscribed(sender)
        outcome
    }

    private fun oneClick(url: String): Outcome = runCatching {
        // RFC 8058: POST with exactly this form body; no cookies, no referrer.
        http.newCall(oneClickRequest(url)).execute().use { if (it.code in 200..299 || it.code == 202) Outcome.Done else Outcome.Failed }
    }.getOrElse {
        MailLog.w(TAG, "one-click unsubscribe failed", it)
        Outcome.Failed
    }

    private suspend fun email(accountId: String, mailto: UnsubscribeOptions.Mailto): Outcome = runCatching {
        val account = checkNotNull(accountDao.get(accountId)).toModel()
        engines.forAccount(account).send(
            account,
            OutgoingMessage(
                from = EmailAddress(account.email, account.displayName),
                to = listOf(EmailAddress(mailto.address)),
                subject = mailto.subject,
                body = mailto.body,
            ),
        )
        Outcome.Done
    }.getOrElse {
        MailLog.w(TAG, "email unsubscribe failed", it)
        Outcome.Failed
    }

    private suspend fun markUnsubscribed(sender: String) {
        val a = sender.lowercase()
        rulesDao.upsertSender((rulesDao.sender(a) ?: SenderEntity(a)).copy(unsubscribedAtMillis = System.currentTimeMillis()))
    }

    companion object {
        private const val TAG = "Unsubscribe"

        /** RFC 8058 one-click: POST with exactly this form body; no cookies, no referrer. */
        fun oneClickRequest(url: String): Request =
            Request.Builder().url(url).post(FormBody.Builder().add("List-Unsubscribe", "One-Click").build()).build()
    }
}

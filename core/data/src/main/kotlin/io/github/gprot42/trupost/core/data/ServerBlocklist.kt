package io.github.gprot42.trupost.core.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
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
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.RulesDao
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.sync.MorePermissionNeededException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import io.github.gprot42.trupost.core.sync.ServerBlocking
import io.github.gprot42.trupost.core.sync.SyncCompanion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

/** Whether an account's server blocks your blocked senders too. */
enum class ServerBlockStatus {
    /** The server has a rule for every blocked sender. */
    ON,

    /** Gmail needs one more permission (to change its filters) first. */
    NEEDS_PERMISSION,
    SIGN_IN_AGAIN,

    /** Not reached yet or refused; tried again with the next sync. */
    FAILED,

    /** The server can't block (a JMAP server without Sieve, such as Fastmail): blocking stays on the phone. */
    UNSUPPORTED,
}

/** What came of updating one account's server from the Blocked senders page. */
sealed interface ServerBlockResult {
    data object Done : ServerBlockResult

    /** [resolution] is the permission screen to show (Gmail's IntentSender); after it, try again. */
    data class NeedsPermission(val resolution: Any) : ServerBlockResult
    data object Failed : ServerBlockResult
}

/**
 * Blocking a sender on the phone also blocks them on each account's server where it can (a Gmail filter, an
 * Outlook or Exchange inbox rule, or a Sieve rule on IMAP servers with server rules turned on), so their mail stays
 * out of the inbox in other apps and on the web too. Only the rules the app made are ever changed.
 *
 * Runs in the background after each block or unblock, and with sync to catch up after a failure. An account is
 * only contacted when its server's copy is out of date. Nothing is put on a server until someone is blocked.
 */
@Singleton
class ServerBlocklist @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engines: EngineRegistry,
    private val accountDao: AccountDao,
    private val rulesDao: RulesDao,
    private val settings: SettingsRepository,
) : SyncCompanion {
    /** Per account: what was last put on its server (a fingerprint of the list) or why it couldn't be. */
    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _status = MutableStateFlow(loadStatus())

    /** Account ID → status, for the accounts whose server can block. */
    val status: StateFlow<Map<String, ServerBlockStatus>> = _status.asStateFlow()

    /** After a block or unblock: update the servers soon, once there is a network. */
    fun changed() {
        val request = OneTimeWorkRequestBuilder<ServerBlocklistWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(WORK, ExistingWorkPolicy.REPLACE, request)
    }

    /** With every sync: catches up any account that failed or changed. Cheap when nothing did. */
    override suspend fun run() = syncAll()

    suspend fun syncAll() {
        val blocked = rulesDao.blockedAddresses().map { it.lowercase() }.toSet()
        val s = settings.current()
        for (account in accountDao.getAll().map { it.toModel() }.filter { !it.needsReauth }) {
            val target = target(account, blocked, s.serverRuleAccounts)
            if (target != null && isStale(account, target)) push(account, target)
        }
        _status.value = loadStatus()
    }

    /** From the Blocked senders page ("Allow" for Gmail): try this account now, asking for permission if needed. */
    suspend fun syncNow(account: Account): ServerBlockResult {
        val blocked = rulesDao.blockedAddresses().map { it.lowercase() }.toSet()
        val target = target(account, blocked, settings.current().serverRuleAccounts) ?: return ServerBlockResult.Failed
        return try {
            (engines.forAccount(account) as ServerBlocking).setServerBlocked(account, target)
            prefs.edit().putString(account.id.value, done(target)).apply()
            ServerBlockResult.Done
        } catch (e: MorePermissionNeededException) {
            ServerBlockResult.NeedsPermission(e.resolution)
        } catch (e: CancellationException) {
            throw e
        } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // shown as "didn't work", and logged
            MailLog.w(TAG, "server block rules failed", e)
            prefs.edit().putString(account.id.value, ServerBlockStatus.FAILED.name).apply()
            ServerBlockResult.Failed
        } finally {
            _status.value = loadStatus()
        }
    }

    /** Out of date on the server. An empty list never needs sending to a server that was never given one. */
    private fun isStale(account: Account, target: Set<String>): Boolean {
        val last = prefs.getString(account.id.value, null)
        val unchanged = last == done(target) || last == UNSUPPORTED + target.sorted().joinToString("\n").hashCode()
        return !unchanged && (target.isNotEmpty() || last != null)
    }

    /**
     * The senders this account's server should block, or null if its server can't. IMAP only when the account has
     * server rules on (and then an empty list takes ours away again when they're turned off).
     */
    private fun target(account: Account, blocked: Set<String>, serverRuleAccounts: Set<String>): Set<String>? {
        if (engines.forAccount(account) !is ServerBlocking) return null
        return if (account.provider == Provider.IMAP && account.id.value !in serverRuleAccounts) emptySet() else blocked
    }

    @Suppress("TooGenericExceptionCaught") // a server's failure is recorded and retried; it never fails the sync
    private suspend fun push(account: Account, target: Set<String>) {
        val outcome = try {
            val engine = engines.forAccount(account) as ServerBlocking
            if (!engine.serverBlockingAvailable(account)) {
                // Asked again only when the list changes, not with every sync.
                UNSUPPORTED + target.sorted().joinToString("\n").hashCode()
            } else {
                engine.setServerBlocked(account, target)
                done(target)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: MorePermissionNeededException) {
            MailLog.i(TAG, "server blocking needs permission: ${e.message}")
            ServerBlockStatus.NEEDS_PERMISSION.name
        } catch (e: ReauthRequiredException) {
            // Not the account's own sign-in failing (that is noticed by sync): only this permission is missing.
            MailLog.i(TAG, "server blocking needs a new sign-in: ${e.message}")
            ServerBlockStatus.SIGN_IN_AGAIN.name
        } catch (e: Exception) {
            MailLog.w(TAG, "server block rules failed", e)
            ServerBlockStatus.FAILED.name
        }
        prefs.edit().putString(account.id.value, outcome).apply()
    }

    private fun loadStatus(): Map<String, ServerBlockStatus> = prefs.all.mapNotNull { (id, value) ->
        val v = value as? String ?: return@mapNotNull null
        id to when {
            v.startsWith(DONE) || v.startsWith(DONE_BEFORE) -> ServerBlockStatus.ON
            v.startsWith(UNSUPPORTED) -> ServerBlockStatus.UNSUPPORTED
            else -> runCatching { ServerBlockStatus.valueOf(v) }.getOrDefault(ServerBlockStatus.FAILED)
        }
    }.toMap()

    private companion object {
        const val TAG = "ServerBlocks"
        const val PREFS = "server_blocks"
        const val WORK = "server-blocks"

        /**
         * Changed once so every server is brought up to date again after an update: that is when the Gmail engine
         * notes which filters are the app's own.
         */
        const val DONE = "done2:"
        const val DONE_BEFORE = "done:"
        const val UNSUPPORTED = "unsupported:"

        /** A fingerprint of the list, so an unchanged list costs nothing. */
        fun done(target: Set<String>) = DONE + target.sorted().joinToString("\n").hashCode()
    }
}

@HiltWorker
class ServerBlocklistWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val blocklist: ServerBlocklist,
) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        blocklist.syncAll()
        return Result.success()
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class ServerBlocklistModule {
    @Binds
    @IntoSet
    abstract fun companion(blocklist: ServerBlocklist): SyncCompanion

    @Binds
    @IntoSet
    abstract fun rulesCompanion(rules: ServerRules): SyncCompanion
}

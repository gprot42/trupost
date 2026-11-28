package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.entity.toModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton
import io.github.gprot42.trupost.core.common.NetworkRoute
import kotlinx.coroutines.flow.combine

/**
 * New mail as it arrives, while the app is on screen or instant notifications are on: listens on every account whose server can tell us about
 * changes (IMAP IDLE) and syncs straight away. Other accounts keep the foreground poll.
 */
@Singleton
class LiveUpdates @Inject constructor(
    private val accountDao: AccountDao,
    private val engines: EngineRegistry,
    private val scheduler: SyncScheduler,
) {
    /**
     * The app on screen and the instant-notifications service both ask for this; whoever comes second waits, so
     * each mail server only ever has one listening connection.
     */
    private val oneAtATime = Mutex()

    /** Runs until cancelled. */
    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    suspend fun run() = oneAtATime.withLock {
        accountDao.observeAll()
            .map { rows -> rows.filter { !it.needsReauth } }
            // The account rows change after every sync (cursor, time); only reconnect when the set of accounts, or
            // an account's server settings, change. Accounts that need signing in again are filtered out above,
            // so fixing one reconnects it.
            .distinctUntilChanged { a, b -> a.map { it.id to it.serverConfig } == b.map { it.id to it.serverConfig } }
            .map { rows -> rows.map { it.toModel() } }
            // A change of route (Tor on or off) drops the open connections and makes new ones the new way.
            .combine(NetworkRoute.current) { accounts, _ -> accounts }
            .flatMapLatest { accounts ->
                MailLog.d(TAG, "watching ${accounts.size} account(s)")
                if (accounts.isEmpty()) {
                    emptyFlow()
                } else {
                    accounts.map { account ->
                        (runCatching { engines.forAccount(account) }.getOrNull()?.inboxChanges(account) ?: emptyFlow())
                            .catch { MailLog.w(TAG, "live updates stopped for an account", it) }
                    }.merge()
                }
            }
            // A burst of server notifications (several messages arriving at once) becomes one sync.
            .debounce(DEBOUNCE_MS)
            .collect {
                MailLog.d(TAG, "change pushed by server; syncing")
                scheduler.syncAfterCurrent()
            }
    }

    private companion object {
        const val TAG = "LiveUpdates"
        const val DEBOUNCE_MS = 500L
    }
}

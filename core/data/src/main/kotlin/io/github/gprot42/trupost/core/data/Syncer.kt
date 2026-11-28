package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.sync.MailEngine
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import javax.inject.Inject
import javax.inject.Singleton

/** Picks the engine for an account's provider. Engines are contributed with @IntoSet from provider modules. */
@Singleton
class EngineRegistry @Inject constructor(
    engines: Set<@JvmSuppressWildcards MailEngine>,
) {
    private val byProvider = engines.associateBy { it.provider }

    fun forAccount(account: Account): MailEngine =
        byProvider[account.provider] ?: error("No engine for ${account.provider}")
}

/** Runs a sync pass for every account. Called by [SyncWorker]; kept separate so it is easy to test. */
class Syncer @Inject constructor(
    private val accountDao: AccountDao,
    private val engines: EngineRegistry,
    private val opsRunner: OpsRunner,
    private val rules: MailRules,
    private val notifier: Notifier,
    private val assistant: AssistantRepository,
    private val listeners: Set<@JvmSuppressWildcards MailboxListener>,
    private val prefetcher: OfflinePrefetcher,
    private val settings: SettingsRepository,
) {
    /** @return true if anything failed in a way worth retrying (network, server 5xx). */
    suspend fun syncAll(): Boolean {
        var retry = false
        val window = SyncSettings.window(settings.current().syncWindowDays)
        for (account in accountDao.getAll().map { it.toModel() }) {
            if (account.needsReauth) continue
            try {
                val engine = engines.forAccount(account)
                // Push local edits first so the server state we pull already includes them.
                if (opsRunner.drain(account.id.value)) retry = true
                engine.deltaSync(account, window)
                prefetcher.run(engine, account)
            } catch (e: ReauthRequiredException) {
                MailLog.w(TAG, "account needs sign-in again", e)
                accountDao.setNeedsReauth(account.id.value, true)
            } catch (e: Exception) {
                MailLog.w(TAG, "sync failed", e)
                retry = true
            }
        }
        // Rules first (block, mute, snooze wake-ups), so notifications only cover what stays in the inbox.
        runCatching { rules.afterSync() }.onFailure { MailLog.w(TAG, "rules failed", it) }
        runCatching { assistant.processPending() }.onFailure { MailLog.w(TAG, "assistant failed", it) }
        runCatching { notifier.notifyNew() }.onFailure { MailLog.w(TAG, "notifications failed", it) }
        listeners.forEach { l -> runCatching { l.onMailboxChanged() }.onFailure { MailLog.w(TAG, "listener failed", it) } }
        return retry
    }

    private companion object {
        const val TAG = "Syncer"
    }
}

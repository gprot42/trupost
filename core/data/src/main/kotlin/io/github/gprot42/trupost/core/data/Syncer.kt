package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.SyncTiming
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.ThreadId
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
        // Downloading bodies and attachments ahead can take a while on a slow network; it waits until new mail
        // has been checked everywhere and notified, so it never holds up a notification.
        val checked = mutableListOf<Pair<MailEngine, io.github.gprot42.trupost.core.model.Account>>()
        for (account in accountDao.getAll().map { it.toModel() }) {
            if (account.needsReauth) continue
            try {
                val engine = engines.forAccount(account)
                val who = account.provider.name.lowercase()
                // Push local edits first so the server state we pull already includes them.
                if (SyncTiming.measure("$who push changes") { opsRunner.drain(account.id.value) }) retry = true
                SyncTiming.measure("$who check", { r -> "changed=${r.changed} removed=${r.removed}${if (r.fullResync) " full" else ""}" }) {
                    engine.deltaSync(account, window)
                }
                checked += engine to account
            } catch (e: ReauthRequiredException) {
                MailLog.w(TAG, "account needs sign-in again", e)
                accountDao.setNeedsReauth(account.id.value, true)
            } catch (e: Exception) {
                MailLog.w(TAG, "sync failed", e)
                retry = true
            }
        }
        // Rules first (block, mute, snooze wake-ups), so notifications only cover what stays in the inbox.
        SyncTiming.measure("rules") {
            runCatching { rules.afterSync() }
                .onSuccess { back -> if (back.isNotEmpty()) notifier.notifySnoozeReturned(back.map { ThreadId(it.threadId) }) }
                .onFailure { MailLog.w(TAG, "rules failed", it) }
        }
        SyncTiming.measure("today cards") { runCatching { assistant.processPending() }.onFailure { MailLog.w(TAG, "assistant failed", it) } }
        SyncTiming.measure("notify") { runCatching { notifier.notifyNew() }.onFailure { MailLog.w(TAG, "notifications failed", it) } }
        listeners.forEach { l -> runCatching { l.onMailboxChanged() }.onFailure { MailLog.w(TAG, "listener failed", it) } }
        for ((engine, account) in checked) {
            try {
                SyncTiming.measure("${account.provider.name.lowercase()} download ahead") { prefetcher.run(engine, account) }
            } catch (e: ReauthRequiredException) {
                MailLog.w(TAG, "account needs sign-in again", e)
                accountDao.setNeedsReauth(account.id.value, true)
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // as above: retried with the next sync
                MailLog.w(TAG, "download ahead failed", e)
                retry = true
            }
        }
        return retry
    }

    private companion object {
        const val TAG = "Syncer"
    }
}

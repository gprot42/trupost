package io.github.gprot42.trupost.core.data

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.Redactor
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.SortRuleDao
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.sync.OtherFiltersException
import io.github.gprot42.trupost.core.sync.ServerFilter
import io.github.gprot42.trupost.core.sync.ServerFilterAction
import io.github.gprot42.trupost.core.sync.ServerFilters
import io.github.gprot42.trupost.core.sync.SyncCompanion
import kotlinx.coroutines.CancellationException
import javax.inject.Inject
import javax.inject.Singleton

/** What came of switching server-side rules on or off. */
sealed interface ServerRulesResult {
    data object Done : ServerRulesResult

    /** The server already runs filters made elsewhere ([name]) and can't run ours as well. */
    data class OtherFilters(val name: String) : ServerRulesResult
    data class Failed(val reason: String) : ServerRulesResult
}

/**
 * Your sorting rules, run by the mail server itself as mail arrives (IMAP servers with Sieve), so mail is sorted
 * while the phone is off and every app sees it sorted. Chosen per account; the server's copy is replaced whenever
 * the rules change. The phone keeps running them too, which changes nothing for mail the server already sorted.
 * Gmail's "Apply label" rules have no IMAP equivalent and stay on the phone.
 */
@Singleton
class ServerRules @Inject constructor(
    private val engines: EngineRegistry,
    private val accountDao: AccountDao,
    private val ruleDao: SortRuleDao,
    private val settings: SettingsRepository,
    private val serverBlocks: ServerBlocklist,
    @ApplicationContext context: Context,
) : SyncCompanion {
    /** Accounts whose server still has the rules as they were before a change that couldn't be sent. */
    private val outdated = context.getSharedPreferences("server_rules_outdated", Context.MODE_PRIVATE)

    /** Whether [account]'s server can run rules. Asks the server, so it needs the network. */
    suspend fun available(account: Account): Boolean =
        (engines.forAccount(account) as? ServerFilters)?.let { runCatching { it.serverFiltersAvailable(account) }.getOrDefault(false) } == true

    @Suppress("TooGenericExceptionCaught") // whatever the server says is shown, rather than crashing the screen
    suspend fun setEnabled(account: Account, on: Boolean): ServerRulesResult = try {
        push(account, on)
        outdated.edit().remove(account.id.value).apply()
        settings.setServerRules(account.id, on)
        // Blocked senders go into (or out of) the same server script.
        serverBlocks.changed()
        ServerRulesResult.Done
    } catch (e: CancellationException) {
        throw e
    } catch (e: OtherFiltersException) {
        ServerRulesResult.OtherFilters(e.name)
    } catch (e: Exception) {
        MailLog.w(TAG, "server rules change failed", e)
        ServerRulesResult.Failed(Redactor.redact(e.message.orEmpty()).take(REASON_LENGTH))
    }

    /** After the rules change: the server copy of every account that has rules on the server. */
    suspend fun rulesChanged() {
        val on = settings.current().serverRuleAccounts
        if (on.isEmpty()) return
        outdated.edit().apply { on.forEach { putBoolean(it, true) } }.apply()
        run()
    }

    /** With every sync: servers that couldn't be reached when the rules changed. Nothing is contacted otherwise. */
    @Suppress("TooGenericExceptionCaught") // whatever went wrong is logged and tried again with the next sync
    override suspend fun run() {
        val waiting = outdated.all.keys intersect settings.current().serverRuleAccounts
        if (waiting.isEmpty()) return
        for (account in accountDao.getAll().map { it.toModel() }.filter { it.id.value in waiting && !it.needsReauth }) {
            try {
                push(account, on = true)
                outdated.edit().remove(account.id.value).apply()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                MailLog.w(TAG, "couldn't update the server's rules", e)
            }
        }
    }

    private suspend fun push(account: Account, on: Boolean) {
        val engine = engines.forAccount(account) as? ServerFilters ?: error("this account's server can't run rules")
        val rules = if (on) {
            ruleDao.all().map { it.toModel() }.filter { it.enabled && it.isValid && (it.accountId == null || it.accountId == account.id) }
        } else {
            emptyList()
        }
        engine.setServerFilters(account, rules.mapNotNull { it.toFilter() })
    }

    private fun SortRule.toFilter(): ServerFilter? {
        val action = when (action) {
            SortAction.MOVE -> ServerFilterAction.MOVE
            SortAction.ARCHIVE -> ServerFilterAction.ARCHIVE
            SortAction.TRASH -> ServerFilterAction.TRASH
            SortAction.READ -> ServerFilterAction.READ
            SortAction.STAR -> ServerFilterAction.STAR
            SortAction.LABEL -> return null
        }
        return ServerFilter(fromContains, subjectContains, toContains, action, target)
    }

    private companion object {
        const val TAG = "ServerRules"
        const val REASON_LENGTH = 200
    }
}

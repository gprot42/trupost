package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.security.TokenStore
import io.github.gprot42.trupost.core.sync.AutoReply
import io.github.gprot42.trupost.core.sync.OtherFiltersException
import io.github.gprot42.trupost.core.sync.PermanentFailureException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The out-of-office reply and sorting rules an IMAP server runs for you, through ManageSieve. The app keeps one
 * script of its own ([SieveScript.NAME]). If the server already runs a script made elsewhere (in webmail, say),
 * ours runs it too where the server can include scripts; where it can't, the app says so rather than turning
 * those filters off.
 */
@Singleton
class ImapSieve @Inject constructor(
    private val accountDao: AccountDao,
    private val tokenStore: TokenStore,
) {
    /** For tests: how a connection is made. */
    internal var connectionFor: (ImapConfig) -> ManageSieveClient = { c ->
        ManageSieveClient(c.imapHost, ManageSieveClient.DEFAULT_PORT, requireTls = c.imapSecurity != Security.NONE)
    }

    /** The reply as kept on the server; null when the server has no ManageSieve with vacation. */
    suspend fun autoReply(account: Account): AutoReply? = reachable(account) { s ->
        if ("vacation" !in s.extensions) return@reachable null
        SieveScript.read(s.getScript(SieveScript.NAME))?.autoReply() ?: AutoReply(enabled = false, subject = "", message = "", endsAtMillis = null)
    }

    suspend fun setAutoReply(account: Account, reply: AutoReply) = update(account) { settings ->
        settings.copy(vacation = SieveSettings.Vacation(reply.enabled, reply.subject.trim(), reply.message, reply.endsAtMillis))
    }

    suspend fun filtersAvailable(account: Account): Boolean = reachable(account) { s -> "fileinto" in s.extensions } == true

    suspend fun setFilters(account: Account, filters: List<SieveFilter>) = update(account) { settings ->
        settings.copy(filters = filters.map { SieveSettings.Filter(it.fromContains, it.subjectContains, it.toContains, it.action, it.folder) })
    }

    suspend fun setBlocked(account: Account, addresses: Set<String>, trash: String?) = update(account) { settings ->
        settings.copy(blocked = addresses.sorted(), blockedFolder = trash.takeIf { addresses.isNotEmpty() })
    }

    /** Runs [block], or gives null when the account's server has no ManageSieve to talk to. */
    private suspend fun <T> reachable(account: Account, block: (ManageSieveClient) -> T?): T? = try {
        withSieve(account, block)
    } catch (e: ConnectException) {
        MailLog.i(TAG, "no filter server: ${e.message}")
        null
    } catch (e: UnknownHostException) {
        MailLog.i(TAG, "no filter server: ${e.message}")
        null
    } catch (e: NoRouteToHostException) {
        MailLog.i(TAG, "no filter server: ${e.message}")
        null
    } catch (e: SocketTimeoutException) {
        MailLog.i(TAG, "filter server didn't answer: ${e.message}")
        null
    }

    private suspend fun update(account: Account, change: (SieveSettings) -> SieveSettings) = withSieve(account) { s ->
        SieveUpdate.run(s, listOf(account.email) + account.aliases.map { it.address }, change)
    }

    private suspend fun <T> withSieve(account: Account, block: (ManageSieveClient) -> T): T = withContext(Dispatchers.IO) {
        val entity = accountDao.get(account.id.value) ?: throw PermanentFailureException("account removed")
        val config = entity.serverConfig?.let(ImapConfig::fromJson) ?: throw ReauthRequiredException(account.id)
        if (config.incoming != Incoming.IMAP) throw PermanentFailureException("filters need an IMAP account")
        val password = tokenStore.get(account.id.value) ?: throw ReauthRequiredException(account.id)
        val client = connectionFor(config)
        try {
            client.connect(config.username, password)
            block(client)
        } catch (e: SieveAuthException) {
            // Not "sign in again": mail itself still works with this password; only the filter server refused it.
            throw PermanentFailureException("the filter server refused the password", e)
        } catch (e: SieveException) {
            throw PermanentFailureException(e.message ?: "the filter server refused", e)
        } finally {
            client.close()
        }
    }

    private companion object {
        const val TAG = "ImapSieve"
    }
}

/** Changes the app's script on the server: what [ImapSieve] does once connected, apart so it can be tested. */
internal object SieveUpdate {
    fun run(s: ManageSieveClient, addresses: List<String>, change: (SieveSettings) -> SieveSettings) {
        val scripts = s.listScripts()
        val active = scripts.firstOrNull { it.second }?.first
        val names = scripts.map { it.first }.toSet()
        val before = SieveScript.read(s.getScript(SieveScript.NAME)) ?: SieveSettings()
        // Another script was running before ours: keep running it too, if the server can include it.
        val other = if (active != null && active != SieveScript.NAME) active else before.include?.takeIf { it in names }
        val next = change(before).copy(include = other)
        if (next.isEmpty) {
            // Nothing for the server to do: keep our settings for next time, and run what ran before ours.
            s.putScript(SieveScript.NAME, build(next.copy(include = null), s, addresses))
            if (active == SieveScript.NAME) s.setActive(other ?: "")
            return
        }
        if (other != null && "include" !in s.extensions) throw OtherFiltersException(other)
        s.putScript(SieveScript.NAME, build(next, s, addresses))
        if (active != SieveScript.NAME) s.setActive(SieveScript.NAME)
    }

    private fun build(settings: SieveSettings, s: ManageSieveClient, addresses: List<String>): String = try {
        SieveScript.build(settings, s.extensions, addresses)
    } catch (e: IllegalArgumentException) {
        throw PermanentFailureException(e.message ?: "the server can't run these filters", e)
    }
}

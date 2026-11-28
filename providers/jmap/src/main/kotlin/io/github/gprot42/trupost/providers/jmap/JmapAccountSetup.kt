package io.github.gprot42.trupost.providers.jmap

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.Redactor
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.security.TokenStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import javax.inject.Inject

fun jmapAccountId(email: String) = "jmap:${email.trim().lowercase()}"

sealed interface JmapSetupResult {
    data class Added(val accountId: AccountId) : JmapSetupResult
    data object WrongSecret : JmapSetupResult
    data class Failed(val reason: String) : JmapSetupResult
}

/** Checks a JMAP server with the given token or password, then adds (or updates) the account. */
class JmapAccountSetup @Inject constructor(
    private val accountDao: AccountDao,
    private val tokenStore: TokenStore,
) {
    /**
     * [sessionUrl] blank means the usual one for the address. With a token, Bearer is tried; some servers take the
     * account password instead, so a refused token is tried once more as a password.
     */
    suspend fun verifyAndAdd(email: String, secret: String, sessionUrl: String): JmapSetupResult = withContext(Dispatchers.IO) {
        val address = email.trim().lowercase()
        val url = sessionUrl.trim().ifEmpty { JmapConfig.sessionUrlFor(address) }
        val attempts = if (JmapConfig.isFastmail(url)) listOf(true) else listOf(true, false)
        var refused = false
        for (bearer in attempts) {
            val config = JmapConfig(url, address, bearer)
            try {
                val session = JmapClient(config, secret.trim()).session()
                MailLog.i(TAG, "JMAP ok (${if (bearer) "token" else "password"}); sending ${if (session.canSubmit) "allowed" else "not allowed"}")
                val id = jmapAccountId(address)
                // Secret first: anything watching the accounts table may connect the moment the row appears.
                tokenStore.put(id, secret.trim())
                accountDao.insertIfAbsent(AccountEntity(id, Provider.JMAP, address, null, serverConfig = config.toJson()))
                accountDao.setServerConfig(id, config.toJson())
                accountDao.setNeedsReauth(id, false)
                return@withContext JmapSetupResult.Added(AccountId(id))
            } catch (e: JmapAuthException) {
                MailLog.w(TAG, "refused with ${if (bearer) "a token" else "a password"}", e)
                refused = true
            } catch (e: IOException) {
                MailLog.w(TAG, "JMAP check failed", e)
                return@withContext JmapSetupResult.Failed(Redactor.redact(e.message.orEmpty()).take(DETAIL_LENGTH))
            }
        }
        if (refused) JmapSetupResult.WrongSecret else JmapSetupResult.Failed("")
    }

    private companion object {
        const val TAG = "JmapSetup"
        const val DETAIL_LENGTH = 200
    }
}

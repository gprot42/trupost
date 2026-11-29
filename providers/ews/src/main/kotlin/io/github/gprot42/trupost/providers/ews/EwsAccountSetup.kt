package io.github.gprot42.trupost.providers.ews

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
import java.net.UnknownHostException
import javax.inject.Inject
import javax.net.ssl.SSLException

sealed interface EwsSetupResult {
    data class Added(val accountId: AccountId) : EwsSetupResult
    data object WrongPassword : EwsSetupResult
    data object CannotReachServer : EwsSetupResult
    data object SecureConnectionFailed : EwsSetupResult
    data class Failed(val reason: String) : EwsSetupResult
}

/** Checks the sign-in against the server before saving anything, so a typo never makes a broken account. */
class EwsAccountSetup @Inject constructor(
    private val accountDao: AccountDao,
    private val tokenStore: TokenStore,
) {
    /** For tests: how the check connects. */
    internal var clientFor: (EwsConfig, String) -> EwsClient = { config, password -> EwsClient(config, password) }

    /**
     * [server] is what the user typed: a name (mail.example.com) or the full EWS address. A blank [username]
     * signs in with the email address; a blank [password] keeps the saved one when signing in again.
     */
    suspend fun verifyAndAdd(email: String, username: String, password: String, server: String): EwsSetupResult = withContext(Dispatchers.IO) {
        val address = email.trim().lowercase()
        val id = ewsAccountId(address)
        val secret = password.ifEmpty { tokenStore.get(id) ?: return@withContext EwsSetupResult.WrongPassword }
        val config = EwsConfig(url = ewsUrl(server), username = username.trim().ifEmpty { address })
        if (!config.url.startsWith("https://")) return@withContext EwsSetupResult.Failed("the address must start with https://")
        try {
            val doc = clientFor(config, secret).call(EwsSoap.getFolders(listOf("inbox")))
            EwsSoap.check(doc)
            MailLog.i(TAG, "Exchange sign-in ok")
        } catch (e: EwsAuthException) {
            MailLog.w(TAG, "Exchange refused the sign-in", e)
            return@withContext EwsSetupResult.WrongPassword
        } catch (e: UnknownHostException) {
            MailLog.w(TAG, "Exchange server not found", e)
            return@withContext EwsSetupResult.CannotReachServer
        } catch (e: SSLException) {
            MailLog.w(TAG, "secure connection to Exchange failed", e)
            return@withContext EwsSetupResult.SecureConnectionFailed
        } catch (e: IOException) {
            MailLog.w(TAG, "Exchange check failed", e)
            return@withContext EwsSetupResult.Failed(Redactor.redact(e.message.orEmpty()).take(DETAIL_LENGTH))
        }
        // Password first: anything watching the accounts table may connect the moment the row appears.
        tokenStore.put(id, secret)
        accountDao.insertIfAbsent(AccountEntity(id, Provider.EXCHANGE, address, null, serverConfig = config.toJson()))
        accountDao.setServerConfig(id, config.toJson())
        accountDao.setNeedsReauth(id, false)
        EwsSetupResult.Added(AccountId(id))
    }

    companion object {
        private const val TAG = "EwsSetup"
        private const val DETAIL_LENGTH = 200

        /** mail.example.com → https://mail.example.com/EWS/Exchange.asmx; a full address is kept as it is. */
        fun ewsUrl(server: String): String {
            val s = server.trim().trimEnd('/')
            val withScheme = if ("://" in s) s else "https://$s"
            val path = withScheme.substringAfter("://").substringAfter('/', "")
            return if (path.isEmpty()) "$withScheme/EWS/Exchange.asmx" else withScheme
        }
    }
}

package com.example.mail.providers.imap

import com.example.mail.core.database.dao.AccountDao
import com.example.mail.core.database.entity.AccountEntity
import com.example.mail.core.model.AccountId
import com.example.mail.core.model.Provider
import com.example.mail.core.security.TokenStore
import jakarta.mail.AuthenticationFailedException
import jakarta.mail.MessagingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.UnknownHostException
import javax.inject.Inject
import javax.net.ssl.SSLException

sealed interface ImapSetupResult {
    data class Added(val accountId: AccountId) : ImapSetupResult
    data object WrongPassword : ImapSetupResult
    data object CannotReachServer : ImapSetupResult
    data object SecureConnectionFailed : ImapSetupResult
    data class Failed(val reason: String) : ImapSetupResult
}

/** Checks IMAP login and SMTP auth before saving anything, so a typo never creates a broken account. */
class ImapAccountSetup @Inject constructor(
    private val accountDao: AccountDao,
    private val tokenStore: TokenStore,
) {
    suspend fun verifyAndAdd(email: String, password: String, config: ImapConfig): ImapSetupResult = withContext(Dispatchers.IO) {
        try {
            ImapClient(config, password).use { client ->
                client.connect()
                client.roles()
                client.verifySmtp()
            }
        } catch (e: AuthenticationFailedException) {
            return@withContext ImapSetupResult.WrongPassword
        } catch (e: MessagingException) {
            return@withContext classify(e)
        }
        val id = "imap:${email.trim().lowercase()}"
        // Password first: anything watching the accounts table may connect the moment the row appears.
        tokenStore.put(id, password)
        accountDao.insertIfAbsent(AccountEntity(id, Provider.IMAP, email.trim().lowercase(), null, serverConfig = config.toJson()))
        accountDao.setServerConfig(id, config.toJson())
        accountDao.setNeedsReauth(id, false)
        ImapSetupResult.Added(AccountId(id))
    }

    private fun classify(e: MessagingException): ImapSetupResult {
        var cause: Throwable? = e
        while (cause != null) {
            when (cause) {
                is UnknownHostException, is java.net.ConnectException, is java.net.SocketTimeoutException ->
                    return ImapSetupResult.CannotReachServer
                is SSLException -> return ImapSetupResult.SecureConnectionFailed
            }
            cause = cause.cause ?: (cause as? MessagingException)?.nextException
        }
        return ImapSetupResult.Failed(e.message.orEmpty().take(200))
    }
}

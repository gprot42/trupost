package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.Redactor
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.security.TokenStore
import jakarta.mail.AuthenticationFailedException
import jakarta.mail.MessagingException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.UnknownHostException
import javax.inject.Inject
import javax.net.ssl.SSLException

fun imapAccountId(email: String) = "imap:${email.trim().lowercase()}"

fun pop3AccountId(email: String) = "pop3:${email.trim().lowercase()}"

/** The account ID for [email] with these settings: IMAP and POP3 accounts are kept apart. */
fun serverAccountId(email: String, config: ImapConfig) =
    if (config.incoming == Incoming.POP3) pop3AccountId(email) else imapAccountId(email)

sealed interface ImapSetupResult {
    data class Added(val accountId: AccountId) : ImapSetupResult

    /** [reason] is what the server said, which often names the real problem ("app password required"). */
    data class WrongPassword(val reason: String = "") : ImapSetupResult

    data object CannotReachServer : ImapSetupResult
    data object SecureConnectionFailed : ImapSetupResult
    data class Failed(val reason: String) : ImapSetupResult
}

/** Checks IMAP login and SMTP auth before saving anything, so a typo never creates a broken account. */
class ImapAccountSetup @Inject constructor(
    private val accountDao: AccountDao,
    private val tokenStore: TokenStore,
) {
    /**
     * Adds the account, or updates its settings if it already exists. A blank [password] keeps the saved one,
     * so server settings can be changed without typing the password again.
     */
    suspend fun verifyAndAdd(email: String, password: String, config: ImapConfig): ImapSetupResult = withContext(Dispatchers.IO) {
        val id = serverAccountId(email, config)
        val pop3 = config.incoming == Incoming.POP3
        val password = password.ifEmpty { tokenStore.get(id) ?: return@withContext ImapSetupResult.WrongPassword() }
        MailLog.i(TAG, "checking ${config.imapHost}:${config.imapPort} (${config.imapSecurity}) and " +
            "${config.smtpHost}:${config.smtpPort} (${config.smtpSecurity})")
        var step = if (pop3) "POP3 sign-in" else "IMAP sign-in"
        try {
            if (pop3) {
                Pop3Client(config, password).use { client ->
                    client.connect()
                    step = "POP3 message list"
                    MailLog.i(TAG, "POP3 ok; ${client.uids().size} messages on the server")
                }
            }
            ImapClient(config, password).use { client ->
                if (!pop3) {
                    client.connect()
                    step = "IMAP folder list"
                    val roles = client.roles()
                    MailLog.i(TAG, "IMAP ok; sent=${roles.sent} trash=${roles.trash} archive=${roles.archive} drafts=${roles.drafts}")
                }
                step = "SMTP sign-in"
                client.verifySmtp()
                MailLog.i(TAG, "SMTP ok")
            }
        } catch (e: AuthenticationFailedException) {
            MailLog.w(TAG, "$step refused: ${e.message}", e)
            return@withContext ImapSetupResult.WrongPassword("$step: ${Redactor.redact(e.message.orEmpty()).take(DETAIL_LENGTH)}")
        } catch (e: MessagingException) {
            MailLog.w(TAG, "$step failed: ${e.message}", e)
            return@withContext classify(e)
        }
        // Password first: anything watching the accounts table may connect the moment the row appears.
        tokenStore.put(id, password)
        val provider = if (pop3) Provider.POP3 else Provider.IMAP
        accountDao.insertIfAbsent(AccountEntity(id, provider, email.trim().lowercase(), null, serverConfig = config.toJson()))
        accountDao.setServerConfig(id, config.toJson())
        accountDao.setNeedsReauth(id, false)
        ImapSetupResult.Added(AccountId(id))
    }

    /** Saved settings of an existing account, for editing. */
    suspend fun savedConfig(accountId: String): ImapConfig? =
        accountDao.get(accountId)?.serverConfig?.let { runCatching { ImapConfig.fromJson(it) }.getOrNull() }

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
        return ImapSetupResult.Failed(Redactor.redact(e.message.orEmpty()).take(DETAIL_LENGTH))
    }

    private companion object {
        const val TAG = "ImapSetup"
        const val DETAIL_LENGTH = 200
    }
}

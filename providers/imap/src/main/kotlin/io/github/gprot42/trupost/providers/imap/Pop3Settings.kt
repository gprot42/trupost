package io.github.gprot42.trupost.providers.imap

import io.github.gprot42.trupost.core.database.dao.AccountDao
import javax.inject.Inject

/** The POP3 "remove mail from the server" choice, kept in the account's server settings. */
class Pop3Settings @Inject constructor(private val accountDao: AccountDao) {
    suspend fun removal(accountId: String): Pop3Removal =
        accountDao.get(accountId)?.serverConfig?.let { runCatching { ImapConfig.fromJson(it) }.getOrNull() }?.pop3Removal ?: Pop3Removal.KEEP

    suspend fun setRemoval(accountId: String, removal: Pop3Removal) {
        val config = accountDao.get(accountId)?.serverConfig?.let(ImapConfig::fromJson) ?: return
        accountDao.setServerConfig(accountId, config.copy(pop3Removal = removal).toJson())
    }
}

package com.example.mail.core.data

import com.example.mail.core.database.dao.AccountDao
import com.example.mail.core.database.entity.toModel
import com.example.mail.core.model.AccountId
import com.example.mail.core.sync.AutoReply
import javax.inject.Inject

/** Out-of-office replies, set on the provider's server so they work while the phone is off. */
class AutoReplies @Inject constructor(
    private val accountDao: AccountDao,
    private val engines: EngineRegistry,
) {
    /** Null if this kind of account has no out-of-office setting the app can reach (IMAP). */
    suspend fun get(id: AccountId): AutoReply? {
        val account = accountDao.get(id.value)?.toModel() ?: return null
        return engines.forAccount(account).autoReply(account)
    }

    suspend fun set(id: AccountId, reply: AutoReply) {
        val account = checkNotNull(accountDao.get(id.value)?.toModel()) { "account gone" }
        engines.forAccount(account).setAutoReply(account, reply)
    }
}

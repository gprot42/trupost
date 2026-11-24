package com.example.mail.providers.gmail

import com.example.mail.core.database.dao.AccountDao
import com.example.mail.core.database.entity.AccountEntity
import com.example.mail.core.model.AccountId
import com.example.mail.core.model.Provider
import javax.inject.Inject

/** Turns a freshly granted access token into a stored account. */
class GmailAccountSetup @Inject constructor(
    private val api: GmailApi,
    private val accountDao: AccountDao,
) {
    suspend fun complete(accessToken: String): AccountId {
        val profile = api.profile("Bearer $accessToken")
        val email = profile.emailAddress.lowercase()
        val id = "gmail:$email"
        accountDao.insertIfAbsent(AccountEntity(id = id, provider = Provider.GMAIL, email = email, displayName = null))
        accountDao.setNeedsReauth(id, false)
        return AccountId(id)
    }
}

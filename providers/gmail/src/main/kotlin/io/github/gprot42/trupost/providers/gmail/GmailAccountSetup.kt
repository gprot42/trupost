package io.github.gprot42.trupost.providers.gmail

import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.Provider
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

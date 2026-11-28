package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.FolderDao
import io.github.gprot42.trupost.core.database.entity.FolderEntity
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.MailFolder
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** Your folders and labels, for the mailbox list and "Move to", and opening a mailbox that isn't synced regularly. */
@Singleton
class FolderRepository @Inject constructor(
    private val folderDao: FolderDao,
    private val accountDao: AccountDao,
    private val engines: EngineRegistry,
    private val settings: SettingsRepository,
) {
    private val refreshedAt = ConcurrentHashMap<String, Long>()

    fun observe(accountId: AccountId?): Flow<List<MailFolder>> = folderDao.observe(accountId?.value).map { rows -> rows.map { it.toModel() } }

    suspend fun forAccount(accountId: AccountId): List<MailFolder> = folderDao.forAccount(accountId.value).map { it.toModel() }

    /**
     * Re-reads the account's folders (and Gmail's "Send mail as" addresses) from the server, at most every few
     * hours unless [force]d: they rarely change, and the list costs a request or more.
     */
    suspend fun refresh(account: Account, force: Boolean = false) {
        val now = System.currentTimeMillis()
        val last = refreshedAt[account.id.value]
        if (!force && last != null && now - last < REFRESH_MS) return
        refreshedAt[account.id.value] = now
        val engine = engines.forAccount(account)
        runCatching { engine.listFolders(account) }
            .onSuccess { list -> folderDao.replace(account.id.value, list.map { FolderEntity(account.id.value, it.labelId, it.name, it.isLabel) }) }
            .onFailure { MailLog.w(TAG, "folder list failed", it) }
        runCatching { engine.sendAsAliases(account) }
            .onSuccess { aliases -> aliases?.let { accountDao.setAliases(account.id.value, it.joinToString("\n") { a -> a.formatted() }) } }
            .onFailure { MailLog.w(TAG, "alias list failed", it) }
    }

    /** Opening Spam, Archive or a folder: fetch its recent mail from each account (or just [accountId]). */
    suspend fun syncMailbox(labelId: String, accountId: AccountId?) {
        val window = SyncSettings.window(settings.current().syncWindowDays)
        val accounts = accountDao.getAll().map { it.toModel() }
            .filter { (accountId == null || it.id == accountId) && !it.needsReauth }
            // A folder label belongs to one account; don't ask the others about it.
            .filter { isShared(labelId) || folderDao.forAccount(it.id.value).any { f -> f.labelId == labelId } }
        for (account in accounts) {
            runCatching { engines.forAccount(account).syncLabel(account, labelId, window) }
                .onFailure { MailLog.w(TAG, "mailbox sync failed", it) }
        }
    }

    private fun isShared(labelId: String) = labelId == io.github.gprot42.trupost.core.model.SystemLabels.SPAM ||
        labelId == io.github.gprot42.trupost.core.model.SystemLabels.ARCHIVE

    private fun io.github.gprot42.trupost.core.model.EmailAddress.formatted() = name?.takeIf { it.isNotBlank() }?.let { "$it <$address>" } ?: address

    private companion object {
        const val TAG = "Folders"
        const val REFRESH_MS = 6 * 60 * 60 * 1000L
    }
}

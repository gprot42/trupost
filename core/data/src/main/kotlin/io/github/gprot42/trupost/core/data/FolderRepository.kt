package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.Redactor
import io.github.gprot42.trupost.core.common.SyncTiming
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.FolderDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.entity.FolderEntity
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.MailFolder
import io.github.gprot42.trupost.core.sync.FolderEditing
import io.github.gprot42.trupost.core.sync.FolderExistsException
import io.github.gprot42.trupost.core.sync.FolderNotEmptyException
import io.github.gprot42.trupost.core.sync.ReauthRequiredException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/** What came of making, renaming or removing a folder. */
sealed interface FolderEditResult {
    /** [labelId] is the folder's (new) label; null after a delete. */
    data class Done(val labelId: String?) : FolderEditResult
    data object Exists : FolderEditResult
    data object NotEmpty : FolderEditResult
    data object SignInAgain : FolderEditResult
    data class Failed(val reason: String) : FolderEditResult
}

/**
 * Your folders and labels, for the mailbox list and "Move to", and opening a mailbox that isn't synced regularly.
 * Also makes, renames and removes them where the provider allows it ([canEdit]).
 */
@Singleton
class FolderRepository @Inject constructor(
    private val folderDao: FolderDao,
    private val accountDao: AccountDao,
    private val engines: EngineRegistry,
    private val settings: SettingsRepository,
    private val messageDao: MessageDao,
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

    /** Whether this account's provider lets apps make and change folders (POP3 has none). */
    fun canEdit(account: Account): Boolean = engines.forAccount(account) is FolderEditing

    suspend fun create(account: Account, name: String): FolderEditResult = edit(account, name) { editor ->
        val made = editor.createFolder(account, name)
        folderDao.insertAll(listOf(FolderEntity(account.id.value, made.labelId, made.name, made.isLabel)))
        made.labelId
    }

    suspend fun rename(account: Account, labelId: String, name: String): FolderEditResult = edit(account, name) { editor ->
        val renamed = editor.renameFolder(account, labelId, name)
        refresh(account, force = true)
        if (renamed.labelId != labelId) syncMailbox(renamed.labelId, account.id)
        renamed.labelId
    }

    suspend fun delete(account: Account, labelId: String): FolderEditResult = edit(account, labelId) { editor ->
        editor.deleteFolder(account, labelId)
        messageDao.removeLabel(account.id.value, labelId)
        refresh(account, force = true)
        null
    }

    @Suppress("TooGenericExceptionCaught") // whatever the server or network says, the screen shows it rather than crashing
    private suspend fun edit(account: Account, name: String, block: suspend (FolderEditing) -> String?): FolderEditResult {
        val editor = engines.forAccount(account) as? FolderEditing ?: return FolderEditResult.Failed("not supported")
        if (name.isBlank()) return FolderEditResult.Failed("no name")
        return try {
            FolderEditResult.Done(block(editor))
        } catch (e: CancellationException) {
            throw e
        } catch (e: FolderExistsException) {
            MailLog.i(TAG, "folder exists: ${e.message}")
            FolderEditResult.Exists
        } catch (e: FolderNotEmptyException) {
            MailLog.i(TAG, "folder not empty: ${e.message}")
            FolderEditResult.NotEmpty
        } catch (e: ReauthRequiredException) {
            MailLog.w(TAG, "folder change needs sign-in", e)
            FolderEditResult.SignInAgain
        } catch (e: Exception) {
            MailLog.w(TAG, "folder change failed", e)
            FolderEditResult.Failed(Redactor.redact(e.message.orEmpty()).take(REASON_LENGTH))
        }
    }

    /** Opening Spam, Archive or a folder: fetch its recent mail from each account (or just [accountId]). */
    suspend fun syncMailbox(labelId: String, accountId: AccountId?) {
        val window = SyncSettings.window(settings.current().syncWindowDays)
        val accounts = accountDao.getAll().map { it.toModel() }
            .filter { (accountId == null || it.id == accountId) && !it.needsReauth }
            // A folder label belongs to one account; don't ask the others about it.
            .filter { isShared(labelId) || folderDao.forAccount(it.id.value).any { f -> f.labelId == labelId } }
        // Which mailbox, by kind only: a folder's name is yours, so it stays out of the log.
        val kind = if (isShared(labelId)) labelId else "folder"
        SyncTiming.note("mailbox $kind accounts=${accounts.size}")
        for (account in accounts) {
            val start = System.currentTimeMillis()
            runCatching { engines.forAccount(account).syncLabel(account, labelId, window) }
                .onSuccess { SyncTiming.note("mailbox $kind ${account.provider} ok ${System.currentTimeMillis() - start}ms") }
                .onFailure {
                    MailLog.w(TAG, "mailbox sync failed", it)
                    SyncTiming.note("mailbox $kind ${account.provider} failed ${it.javaClass.simpleName}")
                }
        }
    }

    private fun isShared(labelId: String) = labelId == io.github.gprot42.trupost.core.model.SystemLabels.SPAM ||
        labelId == io.github.gprot42.trupost.core.model.SystemLabels.ARCHIVE

    private fun io.github.gprot42.trupost.core.model.EmailAddress.formatted() = name?.takeIf { it.isNotBlank() }?.let { "$it <$address>" } ?: address

    private companion object {
        const val TAG = "Folders"
        const val REFRESH_MS = 6 * 60 * 60 * 1000L
        const val REASON_LENGTH = 200
    }
}

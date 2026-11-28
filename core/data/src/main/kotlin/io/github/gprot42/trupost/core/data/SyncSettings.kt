package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.FolderStateDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.model.AccountId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Duration
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/** Settings that change what is synced, applied to the mail already on the phone. */
class SyncSettings @Inject constructor(
    private val settings: SettingsRepository,
    private val accountDao: AccountDao,
    private val folderStateDao: FolderStateDao,
    private val messageDao: MessageDao,
    private val scheduler: SyncScheduler,
) {
    /**
     * Longer: forget each account's sync position so the next sync fetches the extra time from the server.
     * Shorter: delete mail older than the new window from the phone (it stays on the server).
     */
    suspend fun setWindowDays(days: Int) = withContext(NonCancellable + Dispatchers.IO) {
        val old = settings.current().syncWindowDays
        if (days == old) return@withContext
        settings.setSyncWindowDays(days)
        val now = System.currentTimeMillis()
        for (account in accountDao.getAll()) {
            if (days > old) {
                accountDao.updateCursor(account.id, null, account.lastSyncAtMillis ?: now)
                folderStateDao.clear(account.id)
            } else {
                prune(AccountId(account.id), now - TimeUnit.DAYS.toMillis(days.toLong()))
            }
        }
        if (days > old) scheduler.syncNow()
    }

    suspend fun setBackgroundSyncMinutes(minutes: Int) {
        settings.setBackgroundSyncMinutes(minutes)
        scheduler.schedulePeriodic(minutes)
    }

    private suspend fun prune(account: AccountId, before: Long) {
        messageDao.localFilesOlderThan(account.value, before).forEach { path -> runCatching { File(path).delete() } }
        messageDao.deleteOlderThan(account.value, before)
    }

    companion object {
        fun window(days: Int): Duration = Duration.ofDays(days.toLong())
    }
}

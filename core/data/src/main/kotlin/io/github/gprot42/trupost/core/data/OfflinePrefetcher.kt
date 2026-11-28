package io.github.gprot42.trupost.core.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.SystemLabels
import io.github.gprot42.trupost.core.sync.MailEngine
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.TimeUnit
import javax.inject.Inject

/**
 * After each sync, downloads what's needed to read recent mail offline: message bodies always, and attachments
 * when the "download attachments" setting allows it on the current network. Also keeps the account's folder list
 * and aliases current. Failures here never fail the sync.
 */
class OfflinePrefetcher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val messageDao: MessageDao,
    private val mail: MailRepository,
    private val settings: SettingsRepository,
    private val folders: FolderRepository,
) {
    suspend fun run(engine: MailEngine, account: Account) {
        prefetchBodies(engine, account)
        prefetchAttachments(account)
        // Folder list and aliases, every few hours.
        folders.refresh(account)
    }

    private suspend fun prefetchBodies(engine: MailEngine, account: Account) {
        // Sent too: IMAP has no server-side preview, so a reply would otherwise show no snippet.
        val missing = messageDao.missingBodies(account.id.value, SystemLabels.INBOX, BODY_LIMIT) +
            messageDao.missingBodies(account.id.value, SystemLabels.SENT, BODY_LIMIT / 4)
        for (m in missing) {
            runCatching { engine.fetchBody(account, MessageId(m.id)) }
                .onFailure { MailLog.w(TAG, "body prefetch failed", it) }
        }
    }

    private suspend fun prefetchAttachments(account: Account) {
        val allowed = when (settings.current().attachmentDownload) {
            AttachmentDownload.ON_TAP -> false
            AttachmentDownload.WIFI -> isUnmetered()
            AttachmentDownload.ALWAYS -> true
        }
        if (!allowed) return
        val since = System.currentTimeMillis() - TimeUnit.DAYS.toMillis(ATTACHMENT_DAYS)
        for (a in messageDao.attachmentsToPrefetch(account.id.value, since, MAX_ATTACHMENT_BYTES, ATTACHMENT_LIMIT)) {
            runCatching { mail.attachmentFile(a.id) }.onFailure { MailLog.w(TAG, "attachment prefetch failed", it) }
        }
    }

    /** Wi-Fi or Ethernet, as Android sees it: a network the user isn't paying per byte for. */
    private fun isUnmetered(): Boolean {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val caps = cm.getNetworkCapabilities(cm.activeNetwork) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
    }

    private companion object {
        const val TAG = "Prefetch"
        const val BODY_LIMIT = 100
        const val ATTACHMENT_DAYS = 7L
        const val ATTACHMENT_LIMIT = 20
        const val MAX_ATTACHMENT_BYTES = 25L * 1024 * 1024
    }
}

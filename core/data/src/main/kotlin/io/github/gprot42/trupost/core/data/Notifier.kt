package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.model.MessageId
import androidx.core.app.RemoteInput
import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.AccountDao
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.database.dao.RulesDao
import io.github.gprot42.trupost.core.database.entity.MessageEntity
import io.github.gprot42.trupost.core.database.entity.toModel
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.ThreadId
import dagger.hilt.android.AndroidEntryPoint
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.LocalTime
import javax.inject.Inject
import javax.inject.Singleton

/** Decides which new messages deserve a notification. Pure, so it's unit-tested without Android. */
object NotifyFilter {
    fun select(
        candidates: List<MessageEntity>,
        mode: NotifyMode,
        screenerEnabled: Boolean,
        allowed: Set<String>,
        vips: Set<String>,
        blocked: Set<String>,
        muted: Set<String>,
        ownAddresses: Set<String>,
    ): List<MessageEntity> {
        if (mode == NotifyMode.OFF) return emptyList()
        return candidates.filter { m ->
            val from = m.fromAddress.lowercase()
            !m.isRead && from !in ownAddresses && from !in blocked && m.threadId !in muted &&
                (!screenerEnabled || from in allowed) &&
                (mode == NotifyMode.ALL || from in vips)
        }
    }
}

/**
 * Posts new-mail notifications after a sync: one per conversation, grouped per account, each with
 * Archive and Mark read buttons. Account channels let people tune sound per account in system settings.
 */
@Singleton
class Notifier @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountDao: AccountDao,
    private val messageDao: MessageDao,
    private val rulesDao: RulesDao,
    private val settings: SettingsRepository,
) {
    private val manager = NotificationManagerCompat.from(context)

    fun canPost(): Boolean =
        manager.areNotificationsEnabled() &&
            (Build.VERSION.SDK_INT < 33 || ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    /**
     * The app was installed or updated in the last two days. The inbox's "notifications are off" reminder waits
     * that long, so an update isn't followed straight away by a nag about a choice already made.
     */
    fun recentlyUpdated(now: Long = System.currentTimeMillis()): Boolean = runCatching {
        withinQuietPeriod(context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime, now)
    }.getOrDefault(false)

    suspend fun notifyNew() {
        val s = settings.current()
        val accounts = accountDao.getAll().map { it.toModel() }
        val own = accounts.map { it.email.lowercase() }.toSet()
        val allowed = rulesDao.allowedAddresses().toSet()
        val vips = rulesDao.vipAddresses().toSet()
        val blocked = rulesDao.blockedAddresses().toSet()
        val muted = rulesDao.mutedThreads().toSet()
        val now = System.currentTimeMillis()
        for (account in accounts) {
            val acct = account.id.value
            // Never later than now: one message dated in the future would silence everything until that date.
            val since = settings.notifiedUpTo(acct)?.coerceAtMost(now)
            if (since == null) {
                // First sync of this account: everything already there is "old"; never notify a backlog.
                settings.setNotifiedUpTo(acct, (messageDao.latestReceivedAt(acct) ?: now).coerceAtMost(now))
                continue
            }
            val fresh = messageDao.inboxSince(acct, since).filter { it.receivedAtMillis <= now }
            if (fresh.isEmpty()) continue
            settings.setNotifiedUpTo(acct, fresh.maxOf { it.receivedAtMillis })
            val chosen = NotifyFilter.select(fresh, s.notifyModeFor(acct), s.screenerEnabled, allowed, vips, blocked, muted, own)
            if (chosen.isEmpty() || !canPost()) continue
            val quiet = s.quietHoursEnabled && QuietHours.contains(s.quietStart, s.quietEnd, LocalTime.now())
            post(account, chosen, silent = quiet, buttons = s.messageButtons)
        }
    }

    fun notifySnoozeReturned(threads: List<ThreadId>) {
        if (!canPost()) return
        ensureChannel(SNOOZE_CHANNEL, context.getString(R.string.notif_channel_snoozed), null)
        threads.forEach { t ->
            val n = NotificationCompat.Builder(context, SNOOZE_CHANNEL)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(context.getString(R.string.notif_snooze_back))
                .setContentIntent(openThread(t))
                .setAutoCancel(true)
                .build()
            notifySafely(t.value.hashCode(), n)
        }
    }

    /** A message you sent got no reply by the time you chose; [thread] is back in the inbox (null if not synced). */
    fun notifyNoReply(thread: ThreadId?, subject: String) {
        if (!canPost()) return
        ensureChannel(FOLLOW_UP_CHANNEL, context.getString(R.string.notif_channel_follow_ups), null)
        val builder = NotificationCompat.Builder(context, FOLLOW_UP_CHANNEL)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(context.getString(R.string.notif_no_reply))
            .setContentText(subject.ifBlank { context.getString(R.string.notif_no_subject) })
            // The subject is yours, but still not for the lock screen.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .setAutoCancel(true)
        thread?.let { builder.setContentIntent(openThread(it)) }
        notifySafely((FOLLOW_UP_CHANNEL + subject).hashCode(), builder.build())
    }

    fun cancel(threadId: ThreadId) = manager.cancel(threadId.value.hashCode())

    /**
     * Android's own sound, vibration and importance screen for this account's notifications. Creates the channel
     * first, since it otherwise only exists after the first notification.
     */
    fun channelSettingsIntent(account: Account): Intent {
        ensureChannel(channelId(account), account.email, GROUP_ID)
        return Intent(android.provider.Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
            .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, context.packageName)
            .putExtra(android.provider.Settings.EXTRA_CHANNEL_ID, channelId(account))
    }

    /** Clears a removed account's notifications and its notification channel. */
    fun forgetAccount(account: Account) {
        val nm = context.getSystemService(NotificationManager::class.java)
        val group = groupKey(account)
        nm.activeNotifications.filter { it.notification.group == group }.forEach { nm.cancel(it.id) }
        nm.deleteNotificationChannel(channelId(account))
    }

    private fun channelId(account: Account) = "mail_${account.id.value.hashCode()}"

    private fun groupKey(account: Account) = "group_${account.id.value}"

    private fun post(account: Account, messages: List<MessageEntity>, silent: Boolean, buttons: List<MessageButton>) {
        val channel = channelId(account)
        ensureChannel(channel, account.email, GROUP_ID)
        val group = groupKey(account)
        val byThread = messages.groupBy { it.threadId }
        byThread.forEach { (threadId, ms) ->
            val latest = ms.maxBy { it.receivedAtMillis }
            val id = threadId.hashCode()
            val builder = NotificationCompat.Builder(context, channel)
                .setSmallIcon(android.R.drawable.sym_action_email)
                .setContentTitle(latest.fromName?.takeIf { it.isNotBlank() } ?: latest.fromAddress)
                .setContentText(latest.subject)
                .setStyle(NotificationCompat.BigTextStyle().bigText("${latest.subject}\n${latest.snippet}"))
                .setWhen(latest.receivedAtMillis)
                .setShowWhen(true)
                .setCategory(NotificationCompat.CATEGORY_EMAIL)
                .setGroup(group)
                .setAutoCancel(true)
                .setSilent(silent)
                // Lock screen shows only "New message", never sender or subject.
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(
                    NotificationCompat.Builder(context, channel)
                        .setSmallIcon(android.R.drawable.sym_action_email)
                        .setContentTitle(context.getString(R.string.notif_new_message))
                        .build(),
                )
                .setContentIntent(openThread(ThreadId(threadId)))
            // Android shows three actions: the message buttons in your order (Forward needs the app, so it's left
            // out), then Mark read if there's room. Reply works in the notification itself, and from a watch.
            notificationActions(buttons).forEach { kind ->
                when (kind) {
                    MessageButton.REPLY -> builder.addAction(replyAction(threadId, latest.id, id))
                    MessageButton.DELETE ->
                        builder.addAction(0, context.getString(R.string.notif_delete), action(NotificationActionReceiver.ACTION_DELETE, threadId, id))
                    MessageButton.ARCHIVE ->
                        builder.addAction(0, context.getString(R.string.notif_archive), action(NotificationActionReceiver.ACTION_ARCHIVE, threadId, id))
                    MessageButton.FORWARD -> Unit
                }
            }
            if (notificationActions(buttons).size < MaxActions) {
                builder.addAction(0, context.getString(R.string.notif_mark_read), action(NotificationActionReceiver.ACTION_READ, threadId, id))
            }
            if (ms.size > 1) builder.setNumber(ms.size)
            notifySafely(id, builder.build())
        }
        val summary = NotificationCompat.Builder(context, channel)
            .setSmallIcon(android.R.drawable.sym_action_email)
            .setContentTitle(account.email)
            .setContentText(context.resources.getQuantityString(R.plurals.notif_new_conversations, byThread.size, byThread.size))
            .setGroup(group)
            .setGroupSummary(true)
            .setAutoCancel(true)
            .setSilent(true)
            .build()
        notifySafely(group.hashCode(), summary)
    }

    private fun ensureChannel(id: String, name: String, groupId: String?) {
        val nm = context.getSystemService(NotificationManager::class.java)
        if (groupId != null) nm.createNotificationChannelGroup(NotificationChannelGroup(groupId, context.getString(R.string.notif_group_mail)))
        // Creating an existing channel again only renames it (keeping your sound and importance choices), so
        // channel names follow the phone's language.
        val existing = nm.getNotificationChannel(id)
        if (existing == null || existing.name != name) {
            nm.createNotificationChannel(
                NotificationChannel(id, name, NotificationManager.IMPORTANCE_DEFAULT).apply { groupId?.let { group = it } },
            )
        }
    }

    private fun openThread(threadId: ThreadId): PendingIntent {
        val intent = checkNotNull(context.packageManager.getLaunchIntentForPackage(context.packageName))
            .putExtra(EXTRA_THREAD_ID, threadId.value)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, threadId.value.hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun action(action: String, threadId: String, notificationId: Int): PendingIntent {
        val intent = Intent(context, NotificationActionReceiver::class.java)
            .setAction(action)
            .putExtra(EXTRA_THREAD_ID, threadId)
            .putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
        return PendingIntent.getBroadcast(context, (action + threadId).hashCode(), intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun replyAction(threadId: String, messageId: String, notificationId: Int): NotificationCompat.Action {
        val intent = Intent(context, NotificationActionReceiver::class.java)
            .setAction(NotificationActionReceiver.ACTION_REPLY)
            .putExtra(EXTRA_THREAD_ID, threadId)
            .putExtra(NotificationActionReceiver.EXTRA_MESSAGE_ID, messageId)
            .putExtra(NotificationActionReceiver.EXTRA_NOTIFICATION_ID, notificationId)
        // Mutable: Android adds the typed text to it.
        val pending = PendingIntent.getBroadcast(
            context, (NotificationActionReceiver.ACTION_REPLY + threadId).hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val input = RemoteInput.Builder(NotificationActionReceiver.KEY_REPLY_TEXT).setLabel(context.getString(R.string.notif_reply_hint)).build()
        return NotificationCompat.Action.Builder(0, context.getString(R.string.notif_reply), pending)
            .addRemoteInput(input)
            .setAllowGeneratedReplies(false)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()
    }

    @android.annotation.SuppressLint("MissingPermission") // checked in canPost()
    private fun notifySafely(id: Int, notification: android.app.Notification) {
        if (!canPost()) return
        runCatching { manager.notify(id, notification) }.onFailure { MailLog.w("Notifier", "notify failed", it) }
    }

    companion object {
        const val EXTRA_THREAD_ID = "io.github.gprot42.trupost.THREAD_ID"
        private const val GROUP_ID = "mail"
        private const val SNOOZE_CHANNEL = "snoozed"
        private const val FOLLOW_UP_CHANNEL = "follow_ups"
    }
}

/** Android shows at most this many actions on a notification. */
internal const val MaxActions = 3

/** The message buttons a notification offers, in your order: all but Forward, which needs the app open. */
internal fun notificationActions(buttons: List<MessageButton>): List<MessageButton> =
    buttons.filter { it != MessageButton.FORWARD }.distinct().take(MaxActions)

/** Reply, Archive, Delete and Mark read straight from the notification, without opening the app. */
@AndroidEntryPoint
class NotificationActionReceiver : BroadcastReceiver() {
    @Inject lateinit var actions: MailActions

    @Inject lateinit var drafts: DraftRepository

    @Inject lateinit var mail: MailRepository

    @Inject lateinit var pgpMail: PgpMail

    @Inject lateinit var smimeMail: SmimeMail

    override fun onReceive(context: Context, intent: Intent) {
        val threadId = intent.getStringExtra(Notifier.EXTRA_THREAD_ID) ?: return
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, 0)
        val pending = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                when (intent.action) {
                    ACTION_ARCHIVE -> actions.archive(listOf(ThreadId(threadId)))
                    // To Trash, like Delete in the app: recoverable from there.
                    ACTION_DELETE -> actions.trash(listOf(ThreadId(threadId)))
                    ACTION_READ -> actions.setRead(listOf(ThreadId(threadId)), read = true)
                    ACTION_REPLY -> reply(intent, threadId)
                }
                NotificationManagerCompat.from(context).cancel(notificationId)
            } catch (@Suppress("TooGenericExceptionCaught") e: Exception) { // e.g. the message is gone by now: no reason to crash
                MailLog.w("Notifier", "a notification button failed", e)
            } finally {
                pending.finish()
            }
        }
    }

    /** Sends what was typed, then marks the conversation read: you've answered it. */
    private suspend fun reply(intent: Intent, threadId: String) {
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY_TEXT)?.toString()?.takeIf { it.isNotBlank() } ?: return
        val messageId = MessageId(intent.getStringExtra(EXTRA_MESSAGE_ID) ?: return)
        // An encrypted conversation is answered encrypted, never in the clear. Some providers only say what a
        // message holds once its text is fetched; if that can't be done, whether it's encrypted isn't known.
        runCatching { mail.ensureBodies(ThreadId(threadId)) }.onFailure { MailLog.w("Notifier", "couldn't fetch the message to answer", it) }
        val original = mail.messageDetail(messageId)
        val encrypted = original?.takeIf { it.body != null }?.let { pgpMail.looksEncrypted(it) || smimeMail.mayBeEncrypted(it) }
        drafts.replyFromNotification(messageId, text, encrypt = encrypted)
        actions.setRead(listOf(ThreadId(threadId)), read = true)
    }

    companion object {
        const val ACTION_REPLY = "io.github.gprot42.trupost.action.REPLY"
        const val KEY_REPLY_TEXT = "reply_text"
        const val EXTRA_MESSAGE_ID = "message_id"
        const val ACTION_ARCHIVE = "io.github.gprot42.trupost.action.ARCHIVE"
        const val ACTION_DELETE = "io.github.gprot42.trupost.action.DELETE"
        const val ACTION_READ = "io.github.gprot42.trupost.action.READ"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
    }
}

/** How long after an install or update the "notifications are off" reminder stays away. */
internal const val UpdateQuietMillis = 2 * 24 * 60 * 60 * 1000L

internal fun withinQuietPeriod(updatedAt: Long, now: Long): Boolean = now - updatedAt in 0 until UpdateQuietMillis

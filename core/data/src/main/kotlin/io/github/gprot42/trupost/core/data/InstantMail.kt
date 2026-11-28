package io.github.gprot42.trupost.core.data

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import io.github.gprot42.trupost.core.common.MailLog
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import javax.inject.Inject

/**
 * "Instant notifications": new mail shows up within moments even when the app is closed.
 *
 * There is no server of ours to push to the phone (by design: mail never passes through one), and Gmail and
 * Outlook only push to servers. So the phone itself stays in touch: a small foreground service keeps a connection
 * open to mail servers that can announce new mail (IMAP IDLE), and looks in on the others every [POLL_MS]. That
 * costs some battery, so it is off unless switched on in Settings, and Android shows its notification while it runs.
 */
object InstantMail {
    private const val TAG = "InstantMail"

    /** Starts or stops the service to match the setting. Starting only works while the app may start one. */
    fun apply(context: Context, enabled: Boolean) {
        val intent = Intent(context, InstantMailService::class.java)
        if (!enabled) {
            context.stopService(intent)
            return
        }
        // Android refuses to start a foreground service from the background in most cases; the next time the app
        // is opened (or the phone restarts) it starts then.
        runCatching { context.startForegroundService(intent) }
            .onFailure { MailLog.w(TAG, "couldn't start now; will start when the app is next opened", it) }
    }
}

@AndroidEntryPoint
class InstantMailService : Service() {
    @Inject lateinit var liveUpdates: LiveUpdates

    @Inject lateinit var scheduler: SyncScheduler

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var running = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        showNotification()
        if (!running) {
            running = true
            MailLog.i(TAG, "started")
            // Servers that announce new mail (IMAP IDLE): a sync follows each announcement.
            scope.launch { liveUpdates.run() }
            // Everyone else (Gmail, Outlook): ask whether anything changed. An unchanged mailbox costs one small request.
            scope.launch {
                while (true) {
                    scheduler.syncNow()
                    delay(POLL_MS)
                }
            }
        }
        // If Android has to stop the service for memory, bring it back when it can.
        return START_STICKY
    }

    override fun onDestroy() {
        MailLog.i(TAG, "stopped")
        scope.cancel()
        super.onDestroy()
    }

    private fun showNotification() {
        val manager = getSystemService(NotificationManager::class.java)
        val channelName = getString(R.string.notif_channel_instant)
        if (manager.getNotificationChannel(CHANNEL)?.name != channelName) {
            // Minimum importance: no sound, no status-bar icon, folded away at the bottom of the shade.
            manager.createNotificationChannel(NotificationChannel(CHANNEL, channelName, NotificationManager.IMPORTANCE_MIN))
        }
        val open = packageManager.getLaunchIntentForPackage(packageName)
            ?.let { PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE) }
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.sym_action_email)
            .setContentTitle(getString(R.string.notif_instant_title))
            .setContentText(getString(R.string.notif_instant_text))
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private companion object {
        const val TAG = "InstantMail"
        const val CHANNEL = "instant_mail"
        const val NOTIFICATION_ID = 0x1257
        const val POLL_MS = 60_000L
    }
}

/** Brings instant notifications back after the phone restarts or the app is updated. */
@AndroidEntryPoint
class InstantMailStarter : BroadcastReceiver() {
    @Inject lateinit var settings: SettingsRepository

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // One small read from disk; receivers have ten seconds.
        val enabled = runBlocking { settings.current().instantMail }
        if (enabled) InstantMail.apply(context, true)
    }
}

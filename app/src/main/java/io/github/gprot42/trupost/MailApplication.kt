package io.github.gprot42.trupost

import android.app.Application
import android.util.Log
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.SyncTiming
import io.github.gprot42.trupost.core.data.SettingsRepository
import io.github.gprot42.trupost.core.data.SyncScheduler
import kotlinx.coroutines.DelicateCoroutinesApi
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.launch
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import io.github.gprot42.trupost.core.common.NetworkRoute
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChanged

@HiltAndroidApp
class MailApplication : Application(), Configuration.Provider {

    @Inject lateinit var workerFactory: HiltWorkerFactory

    @Inject lateinit var syncScheduler: SyncScheduler

    @Inject lateinit var settingsRepository: SettingsRepository

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder().setWorkerFactory(workerFactory).build()

    override fun onCreate() {
        super.onCreate()
        // Before anything can connect: with Tor on, not one connection may go out directly first.
        val settings = runBlocking { settingsRepository.current() }
        NetworkRoute.set(settings.route())
        WebContentRoute.apply(settings.route())
        @OptIn(DelicateCoroutinesApi::class)
        GlobalScope.launch {
            settingsRepository.settings.map { it.route() }.distinctUntilChanged().collect { via ->
                NetworkRoute.set(via)
                WebContentRoute.apply(via)
            }
        }
        if (BuildConfig.DEBUG) {
            MailLog.install { level, tag, message, t ->
                when (level) {
                    MailLog.Level.DEBUG -> Log.d(tag, message, t)
                    MailLog.Level.INFO -> Log.i(tag, message, t)
                    MailLog.Level.WARN -> Log.w(tag, message, t)
                    MailLog.Level.ERROR -> Log.e(tag, message, t)
                }
            }
        } else {
            // Release builds log only how long checking for mail takes: durations and counts, nothing personal.
            MailLog.install { _, tag, message, _ -> if (tag == SyncTiming.TAG) Log.i(tag, message) }
        }
        // Idempotent (UPDATE keeps the timing). The worker does nothing when there are no accounts.
        @OptIn(DelicateCoroutinesApi::class)
        GlobalScope.launch { syncScheduler.schedulePeriodic(settingsRepository.current().backgroundSyncMinutes) }
    }
}

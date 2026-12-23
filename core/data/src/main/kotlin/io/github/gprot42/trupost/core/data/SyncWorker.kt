package io.github.gprot42.trupost.core.data

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.Multibinds
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.SyncTiming
import io.github.gprot42.trupost.core.sync.SyncCompanion
import dagger.assisted.AssistedInject
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted context: Context,
    @Assisted params: WorkerParameters,
    private val syncer: Syncer,
    private val scheduler: SyncScheduler,
    private val draftSync: DraftSync,
    private val drafts: DraftRepository,
    private val storage: StorageRepository,
    private val companions: Set<@JvmSuppressWildcards SyncCompanion>,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val asked = SyncTiming.requestedAt.getAndSet(0)
        SyncTiming.note(if (asked > 0) "start, ${System.currentTimeMillis() - asked}ms after it was asked for" else "start (scheduled)")
        drafts.recoverInterrupted()
        if (scheduler.offline()) {
            // Nothing can be reached, so don't wait on every account to time out. The next open, pull or scheduled check tries again.
            SyncTiming.note("skipped: no network")
            return Result.success()
        }
        val start = System.currentTimeMillis()
        val shouldRetry = SyncTiming.measure("mail") { syncer.syncAll() }
        scheduler.checked()
        SyncTiming.measure("drafts") { draftSync.pullAll() }
        SyncTiming.measure("tidy") { storage.tidy() }
        companions.forEach { task ->
            SyncTiming.measure(task.javaClass.simpleName) {
                runCatching { task.run() }.onFailure { MailLog.w("SyncWorker", "${task.javaClass.simpleName} failed", it) }
            }
        }
        SyncTiming.note("done ${System.currentTimeMillis() - start}ms")
        return if (shouldRetry && runAttemptCount < MAX_ATTEMPTS) Result.retry() else Result.success()
    }

    private companion object {
        const val MAX_ATTEMPTS = 3
    }
}

@Singleton
class SyncScheduler @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val workManager = WorkManager.getInstance(context)
    private val state = context.getSharedPreferences("sync_state", Context.MODE_PRIVATE)

    /** When mail was last checked (any account, any way), so an open app can keep to the schedule. 0 if never. */
    fun lastCheckedAt(): Long = state.getLong(LAST_CHECK, 0)

    internal fun checked(at: Long = System.currentTimeMillis()) = state.edit().putLong(LAST_CHECK, at).apply()
    private val connectivity = context.getSystemService(android.net.ConnectivityManager::class.java)

    /**
     * No network at all: airplane mode, or Wi-Fi and mobile data both off. A network without verified internet
     * (a LAN-only mail server, captive Wi-Fi) still counts as connected, so those keep working.
     */
    fun offline(): Boolean = connectivity != null && connectivity.activeNetwork == null

    private val constraints = Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    /**
     * Background polling every [minutes] (Android's minimum is 15), or none when 0: then mail is only checked
     * while the app is open, and there are no new-mail notifications.
     */
    fun schedulePeriodic(minutes: Int) {
        if (minutes <= 0) {
            workManager.cancelUniqueWork(PERIODIC)
            return
        }
        val request = PeriodicWorkRequestBuilder<SyncWorker>(minutes.toLong().coerceAtLeast(MIN_PERIOD), TimeUnit.MINUTES)
            .setConstraints(constraints)
            .build()
        // UPDATE keeps the existing schedule's timing when nothing changed, and applies a new interval when it did.
        workManager.enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.UPDATE, request)
    }

    /**
     * Pull-to-refresh, app open, account added. Coalesces with a sync that is already running.
     * No network constraint: Android only counts a network as "connected" once it has verified
     * internet access, which a LAN-only mail server or captive Wi-Fi never passes. Failures just retry.
     */
    fun syncNow() {
        SyncTiming.requestedAt.compareAndSet(0, System.currentTimeMillis())
        val request = OneTimeWorkRequestBuilder<SyncWorker>().build()
        // A check that failed waits (up to hours) before trying again, and while it waited a new request was
        // ignored: pulling down the inbox did nothing. A waiting check is replaced; a running one is left to finish.
        val existing = workManager.getWorkInfosForUniqueWork(NOW)
        existing.addListener(
            {
                val running = runCatching { existing.get().any { it.state == WorkInfo.State.RUNNING } }.getOrDefault(false)
                workManager.enqueueUniqueWork(NOW, if (running) ExistingWorkPolicy.KEEP else ExistingWorkPolicy.REPLACE, request)
            },
            Runnable::run,
        )
    }

    /**
     * Like [syncNow], but if a sync is already running, another one follows it: the server just told us something
     * changed, possibly after the running sync already looked.
     */
    fun syncAfterCurrent() {
        val request = OneTimeWorkRequestBuilder<SyncWorker>().build()
        workManager.enqueueUniqueWork(NOW, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    val isSyncing: Flow<Boolean> = workManager.getWorkInfosForUniqueWorkFlow(NOW).map { infos ->
        // A check waiting to retry after a failure isn't "checking": showing it as such kept the spinner turning
        // and switched off pull-to-refresh for as long as it waited.
        infos.any { it.state == WorkInfo.State.RUNNING || it.state == WorkInfo.State.ENQUEUED && it.runAttemptCount == 0 }
    }

    init {
        // Earlier builds queued this with a network constraint that can wait forever; retire it.
        workManager.cancelUniqueWork(LEGACY_NOW)
    }

    private companion object {
        const val PERIODIC = "sync-periodic"
        const val MIN_PERIOD = 15L
        const val NOW = "sync-now-v2"
        const val LEGACY_NOW = "sync-now"
        const val LAST_CHECK = "last_check_at"
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class SyncCompanionModule {
    /** None is fine: the set is filled by the modules that have work to add. */
    @Multibinds
    abstract fun companions(): Set<SyncCompanion>
}

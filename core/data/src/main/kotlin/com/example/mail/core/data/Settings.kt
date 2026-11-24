package com.example.mail.core.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.mail.core.database.dao.AccountDao
import com.example.mail.core.model.AccountId
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

enum class SwipeAction { ARCHIVE, DELETE, READ_TOGGLE, SNOOZE, NONE }

enum class NotifyMode { ALL, VIP_ONLY, OFF }

data class MailSettings(
    /** Swipe from right to left (the most common, easiest one-handed gesture). */
    val swipeLeft: SwipeAction = SwipeAction.ARCHIVE,
    /** Swipe from left to right. */
    val swipeRight: SwipeAction = SwipeAction.READ_TOGGLE,
    val undoSendSeconds: Int = 10,
    val notifyMode: NotifyMode = NotifyMode.ALL,
    val quietHoursEnabled: Boolean = false,
    /** Hours of the day (0–23); the window may wrap past midnight. */
    val quietStart: Int = 22,
    val quietEnd: Int = 7,
    /** First-time senders wait in the Screener instead of the inbox. */
    val screenerEnabled: Boolean = false,
    /** Require fingerprint/face/screen-lock to open the app; also hides content in the recents screen. */
    val appLockEnabled: Boolean = false,
    /**
     * Short reply suggestions under conversations with people. Worked out on the phone, but Google's ML Kit
     * library also checks in with Google, so it is off until you turn it on.
     */
    val smartReplies: Boolean = false,
) {
    companion object {
        val UNDO_SEND_CHOICES = listOf(5, 10, 20, 30)
    }
}

private val Context.settingsStore by preferencesDataStore(name = "settings")

@Singleton
class SettingsRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountDao: AccountDao,
) {
    private val swipeLeftKey = stringPreferencesKey("swipe_left")
    private val swipeRightKey = stringPreferencesKey("swipe_right")
    private val undoKey = intPreferencesKey("undo_send_seconds")
    private val notifyKey = stringPreferencesKey("notify_mode")
    private val quietKey = booleanPreferencesKey("quiet_enabled")
    private val quietStartKey = intPreferencesKey("quiet_start")
    private val quietEndKey = intPreferencesKey("quiet_end")
    private val screenerKey = booleanPreferencesKey("screener_enabled")
    private val appLockKey = booleanPreferencesKey("app_lock_enabled")
    private val smartRepliesKey = booleanPreferencesKey("smart_replies")

    val settings: Flow<MailSettings> = context.settingsStore.data.map { p ->
        val defaults = MailSettings()
        MailSettings(
            swipeLeft = p[swipeLeftKey].toSwipe() ?: defaults.swipeLeft,
            swipeRight = p[swipeRightKey].toSwipe() ?: defaults.swipeRight,
            undoSendSeconds = p[undoKey]?.takeIf { it in MailSettings.UNDO_SEND_CHOICES } ?: defaults.undoSendSeconds,
            notifyMode = p[notifyKey]?.let { runCatching { NotifyMode.valueOf(it) }.getOrNull() } ?: defaults.notifyMode,
            quietHoursEnabled = p[quietKey] ?: defaults.quietHoursEnabled,
            quietStart = p[quietStartKey]?.takeIf { it in 0..23 } ?: defaults.quietStart,
            quietEnd = p[quietEndKey]?.takeIf { it in 0..23 } ?: defaults.quietEnd,
            screenerEnabled = p[screenerKey] ?: defaults.screenerEnabled,
            appLockEnabled = p[appLockKey] ?: defaults.appLockEnabled,
            smartReplies = p[smartRepliesKey] ?: defaults.smartReplies,
        )
    }

    suspend fun current(): MailSettings = settings.first()

    suspend fun setSwipeLeft(action: SwipeAction) {
        context.settingsStore.edit { it[swipeLeftKey] = action.name }
    }

    suspend fun setSwipeRight(action: SwipeAction) {
        context.settingsStore.edit { it[swipeRightKey] = action.name }
    }

    suspend fun setUndoSendSeconds(seconds: Int) {
        context.settingsStore.edit { it[undoKey] = seconds }
    }

    suspend fun setNotifyMode(mode: NotifyMode) {
        context.settingsStore.edit { it[notifyKey] = mode.name }
    }

    suspend fun setQuietHours(enabled: Boolean, start: Int, end: Int) {
        context.settingsStore.edit {
            it[quietKey] = enabled
            it[quietStartKey] = start.coerceIn(0, 23)
            it[quietEndKey] = end.coerceIn(0, 23)
        }
    }

    suspend fun setAppLock(enabled: Boolean) {
        context.settingsStore.edit { it[appLockKey] = enabled }
    }

    suspend fun setSmartReplies(enabled: Boolean) {
        context.settingsStore.edit { it[smartRepliesKey] = enabled }
    }

    suspend fun setScreenerEnabled(enabled: Boolean) {
        context.settingsStore.edit { it[screenerKey] = enabled }
    }

    /** Last notified message time per account, so each message notifies once and old mail never does. */
    suspend fun notifiedUpTo(accountId: String): Long? = context.settingsStore.data.first()[longPreferencesKey("notified_$accountId")]

    suspend fun setNotifiedUpTo(accountId: String, at: Long) {
        context.settingsStore.edit { it[longPreferencesKey("notified_$accountId")] = at }
    }

    suspend fun setSignature(accountId: AccountId, signature: String) = accountDao.setSignature(accountId.value, signature)

    private fun String?.toSwipe() = this?.let { runCatching { SwipeAction.valueOf(it) }.getOrNull() }
}

package io.github.gprot42.trupost.core.data

import android.content.Context
import android.content.Intent
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.MailDatabase
import io.github.gprot42.trupost.core.database.StorageEncryption
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The "encrypt mail stored on this phone" switch. Changing it closes the database, converts it (see
 * [StorageEncryption]) and starts the app again, since everything holding the old database has to let go of it.
 */
@Singleton
class LocalEncryption @Inject constructor(
    @ApplicationContext private val context: Context,
    private val database: MailDatabase,
) {
    fun isOn(): Boolean = StorageEncryption.isEncrypted(context)

    /**
     * Converts and restarts; doesn't return when it works. If converting fails the old database is still in place,
     * and the app restarts on it all the same, because the database it had open is closed.
     */
    suspend fun switchAndRestart(on: Boolean) {
        withContext(Dispatchers.IO) {
            runCatching { StorageEncryption.closeAndConvert(context, database, encrypt = on) }
                .onFailure { MailLog.w(TAG, "converting the stored mail failed; nothing changed", it) }
        }
        val launch = context.packageManager.getLaunchIntentForPackage(context.packageName)
            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        launch?.let(context::startActivity)
        Runtime.getRuntime().exit(0)
    }

    private companion object {
        const val TAG = "LocalEncryption"
    }
}

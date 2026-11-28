package io.github.gprot42.trupost.core.data

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract.CommonDataKinds.Email
import androidx.core.content.ContextCompat
import io.github.gprot42.trupost.core.common.MailLog
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Email addresses from the phone's own contacts (whatever accounts sync there: Google, a work profile, the SIM),
 * for suggesting recipients. Read on this device when writing a message; never copied to a server, never stored
 * in the app's database. Only used if the setting is on and Android's contacts permission was given.
 */
@Singleton
class PhoneContacts @Inject constructor(@ApplicationContext private val context: Context) {

    val permitted: Boolean
        get() = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /** Address and display name of every contact that has an email address; empty without permission. */
    suspend fun emails(): List<Pair<String, String?>> = withContext(Dispatchers.IO) {
        if (!permitted) return@withContext emptyList()
        runCatching {
            val found = mutableListOf<Pair<String, String?>>()
            context.contentResolver.query(Email.CONTENT_URI, arrayOf(Email.ADDRESS, Email.DISPLAY_NAME_PRIMARY), null, null, null)
                ?.use { rows ->
                    while (rows.moveToNext() && found.size < LIMIT) {
                        val address = rows.getString(0)?.trim().orEmpty()
                        // A contact with no name shows its address as the "name"; that is no name at all.
                        val name = rows.getString(1)?.trim()?.takeIf { it.isNotEmpty() && !it.equals(address, ignoreCase = true) }
                        if ('@' in address) found += address to name
                    }
                }
            found
        }.onFailure { MailLog.w(TAG, "couldn't read phone contacts", it) }.getOrDefault(emptyList())
    }

    private companion object {
        const val TAG = "PhoneContacts"
        const val LIMIT = 5_000
    }
}

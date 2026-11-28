package io.github.gprot42.trupost.providers.carddav

import android.content.Context
import android.content.pm.ApplicationInfo
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.common.Redactor
import io.github.gprot42.trupost.core.database.dao.AddressBookDao
import io.github.gprot42.trupost.core.database.entity.AddressBookCardEntity
import io.github.gprot42.trupost.core.database.entity.AddressBookEntity
import io.github.gprot42.trupost.core.security.TokenStore
import io.github.gprot42.trupost.core.sync.SyncCompanion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** An address book as Settings shows it. */
data class AddressBook(
    val id: String,
    val name: String,
    val server: String,
    val cards: Int,
    val lastSyncAtMillis: Long?,
    val lastError: String?,
)

sealed interface AddAddressBookResult {
    data class Added(val count: Int) : AddAddressBookResult
    data object WrongPassword : AddAddressBookResult

    /** The server answered, but had no address books for this user. */
    data object NoneFound : AddAddressBookResult
    data class Failed(val reason: String) : AddAddressBookResult
}

/**
 * Address books on CardDAV servers (Fastmail, iCloud, Nextcloud, mailbox.org, Stalwart…), kept on the phone for
 * address suggestions. Read-only: nothing is ever changed on the server. A copy of each book is kept in the app's
 * database (covered by "Encrypt mail stored on this phone") so suggestions work offline; only cards whose version
 * tag changed are fetched again. Updated with the background sync every few hours, and whenever asked.
 */
@Singleton
class AddressBooks @Inject constructor(
    @ApplicationContext private val context: Context,
    private val dao: AddressBookDao,
    private val tokens: TokenStore,
) : SyncCompanion {
    private val lock = Mutex()

    /** Plain http only for local test servers, in debug builds. */
    private val allowCleartext = context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0

    internal var clientFor: (username: String, password: String) -> CardDavClient = { u, p -> CardDavClient(u, p, allowCleartext) }

    val books: Flow<List<AddressBook>> = combine(dao.observe(), dao.observeCounts()) { books, counts ->
        val byBook = counts.associate { it.bookId to it.count }
        books.map { AddressBook(it.id, it.displayName ?: it.url, hostOf(it.url), byBook[it.id] ?: 0, it.lastSyncAtMillis, it.lastError) }
    }

    /**
     * Finds the user's address books on [server] and adds them all, then fetches their cards. [password] null means
     * the password of [accountId], the mail account this was set up from.
     */
    suspend fun add(server: String, username: String, password: String?, accountId: String? = null): AddAddressBookResult =
        withContext(Dispatchers.IO) {
            val secret = password?.takeIf { it.isNotEmpty() } ?: accountId?.let { tokens.get(it) }
                ?: return@withContext AddAddressBookResult.WrongPassword
            val found = try {
                clientFor(username.trim(), secret).discover(server)
            } catch (e: CardDavAuthException) {
                MailLog.i(TAG, "address book refused the password: ${e.message}")
                return@withContext AddAddressBookResult.WrongPassword
            } catch (e: IOException) {
                MailLog.w(TAG, "address book discovery failed", e)
                return@withContext AddAddressBookResult.Failed(Redactor.redact(e.message.orEmpty()).take(DETAIL_LENGTH))
            }
            if (found.isEmpty()) return@withContext AddAddressBookResult.NoneFound
            val known = dao.all().map { it.url }.toSet()
            val added = found.filter { it.url !in known }.map { book ->
                val id = UUID.randomUUID().toString()
                // The secret first: a sync running meanwhile must find it.
                tokens.put(slot(id), secret)
                dao.insert(AddressBookEntity(id, book.url, username.trim(), book.name, accountId))
                id
            }
            added.forEach { id -> dao.get(id)?.let { sync(it) } }
            AddAddressBookResult.Added(found.size)
        }

    /** A new password for a book the server stopped accepting (or restored from a backup without one). */
    suspend fun setPassword(id: String, password: String) {
        tokens.put(slot(id), password)
        dao.get(id)?.let { sync(it) }
    }

    suspend fun remove(id: String) {
        dao.delete(id)
        tokens.remove(slot(id))
    }

    /** Every book not updated for a while (with the background sync). */
    override suspend fun run() = syncAll(force = false)

    suspend fun syncAll(force: Boolean = true) {
        val now = System.currentTimeMillis()
        dao.all().filter { force || (it.lastSyncAtMillis ?: 0) + EVERY_MS < now }.forEach { sync(it) }
    }

    /** Brings one book up to date: fetches new and changed cards, forgets removed ones. */
    private suspend fun sync(book: AddressBookEntity) = lock.withLock {
        withContext(Dispatchers.IO) {
            val error = try {
                val password = tokens.get(slot(book.id)) ?: throw CardDavAuthException("no password stored")
                update(book, clientFor(book.username, password))
                null
            } catch (e: CardDavAuthException) {
                MailLog.w(TAG, "address book refused the password", e)
                WRONG_PASSWORD
            } catch (e: IOException) {
                MailLog.w(TAG, "address book sync failed", e)
                Redactor.redact(e.message.orEmpty()).take(DETAIL_LENGTH)
            }
            dao.synced(book.id, System.currentTimeMillis(), error)
        }
    }

    private suspend fun update(book: AddressBookEntity, client: CardDavClient) {
        val remote = client.etags(book.url)
        val local = dao.etags(book.id).associate { it.url to it.etag }
        val gone = local.keys - remote.keys
        if (gone.isNotEmpty()) gone.chunked(SQL_CHUNK).forEach { dao.deleteCards(book.id, it) }
        // New, changed, or without a version tag to compare (fetched every time then).
        val wanted = remote.filter { (url, tag) -> url !in local || tag == null || local[url] != tag }.keys.toList()
        if (wanted.isEmpty()) return
        val cards = client.fetch(book.url, wanted).map { fetched ->
            val person = VCard.parse(fetched.vcard).firstOrNull()
            AddressBookCardEntity(book.id, fetched.url, fetched.etag ?: remote[fetched.url], person?.name, person?.emails.orEmpty().joinToString("\n"))
        }
        cards.chunked(SQL_CHUNK).forEach { dao.upsertCards(it) }
        MailLog.d(TAG, "address book: ${cards.size} fetched, ${gone.size} removed")
    }

    companion object {
        private const val TAG = "AddressBooks"
        private const val DETAIL_LENGTH = 200
        private const val SQL_CHUNK = 200
        private const val EVERY_MS = 6 * 60 * 60 * 1000L

        /** Stored as a book's last error when the server refused the password; Settings says so in words. */
        const val WRONG_PASSWORD = "wrong-password"

        private fun slot(id: String) = "carddav:$id"

        private fun hostOf(url: String) = url.substringAfter("://").substringBefore('/').substringBefore(':')

        /**
         * Where a provider keeps its contacts, for the "from an account" shortcut. Others get the domain itself,
         * which finds the server through /.well-known/carddav if it publishes one.
         */
        fun serverFor(email: String): String {
            val domain = email.substringAfter('@').lowercase()
            return when {
                domain in setOf("icloud.com", "me.com", "mac.com") -> "https://contacts.icloud.com"
                domain in FASTMAIL || domain.endsWith(".fastmail.com") -> "https://carddav.fastmail.com"
                domain == "mailbox.org" -> "https://dav.mailbox.org"
                domain == "posteo.de" || domain == "posteo.net" -> "https://posteo.de:8843"
                domain.startsWith("gmx.") -> "https://carddav.gmx.net"
                domain == "web.de" -> "https://carddav.web.de"
                domain.startsWith("yahoo.") || domain == "ymail.com" -> "https://carddav.address.yahoo.com"
                else -> "https://$domain"
            }
        }

        private val FASTMAIL = setOf("fastmail.com", "fastmail.fm", "messagingengine.com")
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class AddressBooksModule {
    @Binds
    @IntoSet
    abstract fun companion(books: AddressBooks): SyncCompanion
}

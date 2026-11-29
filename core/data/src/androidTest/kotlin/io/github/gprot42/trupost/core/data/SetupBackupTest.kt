package io.github.gprot42.trupost.core.data

import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.crypto.card.SoftCard
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeys
import io.github.gprot42.trupost.core.database.MailDatabase
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.database.entity.AddressBookEntity
import io.github.gprot42.trupost.core.database.entity.MaskedServiceEntity
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.security.TokenStore
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** The settings backup carries security keys and address books (never their passwords) to a fresh phone. */
@RunWith(AndroidJUnit4::class)
class SetupBackupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val file = File(context.cacheDir, "backup-test.pgp")
    private val databases = mutableListOf<MailDatabase>()

    private class MemoryTokens : TokenStore {
        val values = HashMap<String, String>()
        override suspend fun put(accountId: String, secret: String) { values[accountId] = secret }
        override suspend fun get(accountId: String): String? = values[accountId]
        override suspend fun remove(accountId: String) { values.remove(accountId) }
    }

    /** One phone: its own database and secrets (the files of known keys are shared, which this test doesn't mind). */
    private inner class Phone {
        val db = Room.inMemoryDatabaseBuilder(context, MailDatabase::class.java).allowMainThreadQueries().build().also { databases += it }
        val tokens = MemoryTokens()
        val pgp = PgpRepository(context, tokens, db.accountDao(), SecurityKeys(context))
        val backup = SetupBackup(
            context, SettingsRepository(context, db.accountDao()), db.accountDao(), db.rulesDao(), db.sortRuleDao(), pgp,
            SmimeRepository(context, tokens, db.accountDao()), db.addressBookDao(), tokens, db.maskedDao(),
        )

        suspend fun account(id: String, email: String) = db.accountDao().insertIfAbsent(AccountEntity(id, Provider.IMAP, email, null))
    }

    @Before
    fun setUp() {
        File(context.filesDir, "pgp-keys").deleteRecursively()
    }

    @After
    fun tearDown() {
        databases.forEach { it.close() }
        file.delete()
        File(context.filesDir, "pgp-keys").deleteRecursively()
    }

    @Test
    fun securityKeysAndAddressBooksComeBack() = runBlocking {
        val made = SoftCard.curve25519()
        val old = Phone()
        old.account("imap:me@example.test", "me@example.test")
        old.account("imap:other@example.test", "other@example.test")
        val certificate = io.github.gprot42.trupost.core.crypto.Pgp.readPublicKeys(made.publicArmored.toByteArray()).single()
        old.pgp.restoreSecurityKey("imap:me@example.test", "0006 12345678\n" + certificate.armored)
        old.db.addressBookDao().insert(AddressBookEntity("b1", "https://dav.example.test/me/", "me@example.test", "Friends", "imap:me@example.test"))
        old.db.addressBookDao().insert(AddressBookEntity("b2", "https://other.example.test/book/", "someone", "Work", null))
        old.tokens.put("carddav:b1", "dav-password")
        old.tokens.put("carddav:b2", "other-password")
        old.db.maskedDao().insertService(MaskedServiceEntity("m1", "SIMPLELOGIN", "SimpleLogin", null, null))
        old.tokens.put("masked:m1", "sl-key")
        old.backup.write(Uri.fromFile(file), "a long passphrase".toCharArray(), includeOwnKeys = false)
        assertFalse("a password went into the backup", file.readText().contains("dav-password"))

        val new = Phone()
        new.account("imap:me@example.test", "me@example.test")
        new.tokens.put("imap:me@example.test", "account-password")
        new.backup.restore(Uri.fromFile(file), "a long passphrase".toCharArray())

        val key = new.pgp.securityKey("imap:me@example.test")
        assertNotNull(key)
        assertEquals("0006 12345678", key!!.serial)
        assertEquals(certificate.info.fingerprint, key.certificate.info.fingerprint)

        val books = new.db.addressBookDao().all().associateBy { it.displayName }
        assertEquals(setOf("Friends", "Work"), books.keys)
        // Added from an account that is here again: it uses that account's password.
        assertNull(books.getValue("Friends").lastError)
        assertEquals("account-password", new.tokens.values["carddav:${books.getValue("Friends").id}"])
        // The other asks for its password.
        assertEquals("wrong-password", books.getValue("Work").lastError)
        assertNull(new.tokens.values["carddav:${books.getValue("Work").id}"])

        // The masked-address service came back without its key (not chosen), and asks for it.
        val service = new.db.maskedDao().services().single()
        assertEquals("wrong-key", service.lastError)
        assertNull(new.tokens.values["masked:m1"])
        assertFalse("a masked-address key went into the backup", file.readText().contains("sl-key"))
    }

    @Test
    fun maskedKeysComeBackWhenChosen() = runBlocking {
        val old = Phone()
        old.db.maskedDao().insertService(MaskedServiceEntity("m1", "ADDY", "addy.io", null, null))
        old.tokens.put("masked:m1", "addy-key")
        old.backup.write(Uri.fromFile(file), "a long passphrase".toCharArray(), includeOwnKeys = true)
        val new = Phone()
        new.backup.restore(Uri.fromFile(file), "a long passphrase".toCharArray())
        assertEquals("addy-key", new.tokens.values["masked:m1"])
        assertNull(new.db.maskedDao().services().single().lastError)
    }
}

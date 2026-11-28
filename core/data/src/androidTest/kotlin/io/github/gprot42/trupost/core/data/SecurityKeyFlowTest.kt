package io.github.gprot42.trupost.core.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.github.gprot42.trupost.core.crypto.Pgp
import io.github.gprot42.trupost.core.crypto.PgpSignature
import io.github.gprot42.trupost.core.crypto.card.SoftCard
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyCancelledException
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyPrompt
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyPrompt.Stage
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyPurpose
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeys
import io.github.gprot42.trupost.core.database.MailDatabase
import io.github.gprot42.trupost.core.database.entity.AccountEntity
import io.github.gprot42.trupost.core.model.Account
import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.Provider
import io.github.gprot42.trupost.core.security.TokenStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * The whole security-key path on a device: the prompt's steps, a wrong PIN, the wrong key, giving up, and the
 * repository opening, signing and sealing with the key. [SoftCard] stands in for the key, handed over the way
 * NFC hands one over.
 */
@RunWith(AndroidJUnit4::class)
class SecurityKeyFlowTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: MailDatabase
    private lateinit var keys: SecurityKeys
    private lateinit var pgp: PgpRepository
    private val made = SoftCard.curve25519()
    private val card = made.card()
    private val account = Account(AccountId(ACCOUNT), Provider.IMAP, "me@example.test", "Me")
    private val text = "Opened with a key on a ring.\n".toByteArray()
    private val background = CoroutineScope(Dispatchers.Default)

    private class MemoryTokens : TokenStore {
        private val values = HashMap<String, String>()
        override suspend fun put(accountId: String, secret: String) { values[accountId] = secret }
        override suspend fun get(accountId: String): String? = values[accountId]
        override suspend fun remove(accountId: String) { values.remove(accountId) }
    }

    @Before
    fun setUp() = runBlocking {
        File(context.filesDir, "pgp-keys").deleteRecursively()
        db = Room.inMemoryDatabaseBuilder(context, MailDatabase::class.java).allowMainThreadQueries().build()
        db.accountDao().insertIfAbsent(AccountEntity(ACCOUNT, Provider.IMAP, "me@example.test", "Me"))
        keys = SecurityKeys(context)
        pgp = PgpRepository(context, MemoryTokens(), db.accountDao(), keys)
        pgp.importPublic(made.publicArmored.toByteArray())
        Unit
    }

    @After
    fun tearDown() {
        db.close()
        File(context.filesDir, "pgp-keys").deleteRecursively()
    }

    private suspend fun stage(stage: Stage): SecurityKeyPrompt = withTimeout(TIMEOUT) { keys.prompt.first { it?.stage == stage }!! }

    private suspend fun setUpKey() {
        val read = background.async { pgp.setUpSecurityKey(account) }
        stage(Stage.PRESENT)
        keys.offer(card)
        assertTrue(withTimeout(TIMEOUT) { read.await() } is SecurityKeyRead.Done)
    }

    @Test
    fun setUpFindsTheCertificateOnThePhone() = runBlocking {
        setUpKey()
        val setup = pgp.securityKey(ACCOUNT)
        assertNotNull(setup)
        setup!!
        assertEquals("0006 12345678", setup.serial)
        assertEquals(setup.certificate.info.fingerprint, pgp.ownKey(ACCOUNT)!!.info.fingerprint)
        assertNull(keys.prompt.value)
    }

    @Test
    fun aWrongPinAsksAgainThenTheMessageOpens() = runBlocking {
        setUpKey()
        val message = Pgp.encrypt(text, listOf(made.publicArmored))
        try {
            pgp.decrypt(message)
            fail("opened without the key")
        } catch (e: NeedsSecurityKeyException) {
            assertEquals(ACCOUNT, e.accountId)
        }

        val opening = background.async { pgp.decryptWithSecurityKey(ACCOUNT, message, SecurityKeyPurpose.OPEN_MESSAGE) }
        stage(Stage.PIN)
        keys.enterPin("000000".toCharArray())
        stage(Stage.PRESENT)
        keys.offer(card)
        assertEquals(2, stage(Stage.PIN).triesLeft)
        keys.enterPin(SoftCard.PIN.toCharArray())
        stage(Stage.PRESENT)
        keys.offer(card)
        assertArrayEquals(text, withTimeout(TIMEOUT) { opening.await() }.plain)
        assertNull(keys.prompt.value)
    }

    @Test
    fun anotherKeyIsTurnedAway() = runBlocking {
        setUpKey()
        val message = Pgp.encrypt(text, listOf(made.publicArmored))
        val opening = background.async { pgp.decryptWithSecurityKey(ACCOUNT, message, SecurityKeyPurpose.OPEN_MESSAGE) }
        stage(Stage.PIN)
        keys.enterPin(SoftCard.PIN.toCharArray())
        stage(Stage.PRESENT)
        keys.offer(SoftCard.curve25519().card())
        withTimeout(TIMEOUT) { keys.prompt.first { it?.notice == SecurityKeyPrompt.Notice.WRONG_KEY } }
        keys.offer(card)
        assertArrayEquals(text, withTimeout(TIMEOUT) { opening.await() }.plain)
    }

    @Test
    fun givingUpEndsIt() = runBlocking {
        setUpKey()
        val opening = background.async {
            runCatching { pgp.decryptWithSecurityKey(ACCOUNT, Pgp.encrypt(text, listOf(made.publicArmored)), SecurityKeyPurpose.OPEN_MESSAGE) }
        }
        stage(Stage.PIN)
        keys.cancel()
        assertTrue(withTimeout(TIMEOUT) { opening.await() }.exceptionOrNull() is SecurityKeyCancelledException)
        assertNull(keys.prompt.value)
    }

    /** Sending: the draft kept encrypted is opened and the message signed, all in one tap; the recipient verifies it. */
    @Test
    fun sealsAndSignsForARecipient() = runBlocking {
        setUpKey()
        val friend = Pgp.generate("Friend", "friend@example.test")
        pgp.importPublic(friend.publicArmored.toByteArray())
        val draft = pgp.encryptToSelf(ACCOUNT, "the draft")!!.toByteArray()
        try {
            pgp.encryptFor(ACCOUNT, listOf("friend@example.test"), text)
            fail("signed without the key")
        } catch (e: NeedsSecurityKeyException) {
            // As it should: only the screen can ask for the key.
        }

        val sending = background.async {
            pgp.encryptWithSecurityKey(ACCOUNT, listOf("friend@example.test")) { decrypt -> decrypt(draft) + text }
        }
        stage(Stage.PIN)
        keys.enterPin(SoftCard.PIN.toCharArray())
        stage(Stage.PRESENT)
        keys.offer(card)
        val sealed = withTimeout(TIMEOUT) { sending.await() }

        val opened = Pgp.decrypt(sealed.toByteArray(), listOf(friend.secretArmored), listOf(made.publicArmored))
        assertArrayEquals("the draft".toByteArray() + text, opened.plain)
        assertTrue("signature: ${opened.signature}", opened.signature is PgpSignature.Good)
    }

    private companion object {
        const val ACCOUNT = "imap:me@example.test"
        const val TIMEOUT = 20_000L
    }
}

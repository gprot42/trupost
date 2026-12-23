package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.database.dao.MessageDao
import io.github.gprot42.trupost.core.safety.Safety
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Autocrypt (autocrypt.org): mail apps put the sender's public key in a header of ordinary mail, so that after
 * one exchange both sides can encrypt without anyone sending keys by hand.
 */
object Autocrypt {
    class Header(val address: String, val keydata: ByteArray, val preferEncrypt: Boolean)

    /** The header value for our own mail. Folded: mail headers have a line limit and a key is long. */
    fun headerValue(address: String, keydataBase64: String): String =
        "addr=$address; prefer-encrypt=mutual; keydata=\r\n " + keydataBase64.chunked(LINE).joinToString("\r\n ")

    /**
     * Reads a header value. Null if it is malformed or carries an attribute we don't know and may not ignore
     * (the standard says such a header must be dropped whole; names starting with "_" are ignorable).
     */
    fun parse(value: String): Header? {
        val attributes = value.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { part ->
            val name = part.substringBefore('=').trim().lowercase()
            name to part.substringAfter('=', "").trim()
        }
        val byName = attributes.toMap()
        val understood = attributes.all { (name, _) -> name in KNOWN || name.startsWith("_") }
        val address = byName["addr"]?.lowercase()?.takeIf { '@' in it }
        val keydata = byName["keydata"]?.filterNot { it.isWhitespace() }?.takeIf { it.isNotEmpty() }
            ?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
        return if (understood && address != null && keydata != null) Header(address, keydata, byName["prefer-encrypt"] == "mutual") else null
    }

    /**
     * Whether a key that arrived in a header may be believed. Anyone can put any key in a header and forge the
     * sender, which would trick us into encrypting to the wrong person, so:
     * - it must name the address the mail is from;
     * - if the mail failed your provider's sender checks, never;
     * - if it passed them, yes;
     * - if your provider said nothing either way, only when there is no key for that person yet.
     */
    fun mayAccept(header: Header, fromAddress: String, authResults: String?, haveKeyAlready: Boolean): Boolean {
        if (!header.address.equals(fromAddress.trim(), ignoreCase = true)) return false
        val auth = Safety.parseAuth(authResults) ?: return !haveKeyAlready
        val passed = auth.confirms(fromAddress.trim().substringAfterLast('@').lowercase())
        val failed = auth.dmarc == "fail" || auth.dkim == "fail" || auth.spf == "fail"
        return when {
            failed -> false
            passed -> true
            else -> !haveKeyAlready
        }
    }

    private val KNOWN = setOf("addr", "prefer-encrypt", "keydata")
    private const val LINE = 72
}

/** After each sync: picks up the keys that arrived in Autocrypt headers. */
@Singleton
class AutocryptLearner @Inject constructor(
    private val messageDao: MessageDao,
    private val pgp: PgpRepository,
) : MailboxListener {
    override suspend fun onMailboxChanged() {
        while (true) {
            val rows = messageDao.autocryptPending(BATCH)
            if (rows.isEmpty()) return
            var learned = 0
            for (row in rows) {
                val header = Autocrypt.parse(row.autocrypt) ?: continue
                val have = pgp.keysFor(header.address).isNotEmpty()
                if (Autocrypt.mayAccept(header, row.fromAddress, row.authResults, have)) {
                    learned += pgp.importAutomatic(header.address, header.keydata)
                }
            }
            messageDao.autocryptDone(rows.map { it.id })
            if (learned > 0) MailLog.i(TAG, "learned $learned key(s) from Autocrypt headers")
            if (rows.size < BATCH) return
        }
    }

    private companion object {
        const val TAG = "Autocrypt"
        const val BATCH = 100
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class AutocryptModule {
    @Binds
    @IntoSet
    abstract fun learner(learner: AutocryptLearner): MailboxListener
}

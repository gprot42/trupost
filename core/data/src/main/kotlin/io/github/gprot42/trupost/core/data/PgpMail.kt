package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.crypto.Pgp
import io.github.gprot42.trupost.core.crypto.PgpDecrypted
import io.github.gprot42.trupost.core.crypto.PgpException
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyCancelledException
import io.github.gprot42.trupost.core.data.securitykey.SecurityKeyPurpose
import io.github.gprot42.trupost.core.crypto.PgpPublicKey
import io.github.gprot42.trupost.core.crypto.PgpSignature
import io.github.gprot42.trupost.core.html.HtmlSanitizer
import io.github.gprot42.trupost.core.mime.DraftMime
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.MessageBody
import io.github.gprot42.trupost.core.model.MessageDetail
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** A file that was inside an encrypted message. Held in memory; written to the cache only when opened. */
class OpenedFile(val name: String, val mimeType: String, val bytes: ByteArray)

/** Who signed a message, as far as could be told. */
class Signer(val state: State, val name: String? = null) {
    enum class State {
        /** Not signed. */
        NONE,

        /** The signature is right and we know whose it is. */
        GOOD,

        /** Signed, but we have nothing to check the signature against (no public key for the signer). */
        UNKNOWN,

        /** The signature is right, but the certificate isn't vouched for by an authority the phone trusts, or names another address. */
        UNVOUCHED,

        /** The signature is right, but the key isn't known to be the sender's. */
        OTHER_KEY,

        /** The signature does not match: altered, or not from who it says. */
        BAD,
    }
}

/** What became of trying to read one encrypted or signed message. */
class OpenedMail(
    val outcome: Outcome,
    /** The readable content, when it had to be unwrapped. Never stored: it exists while the conversation is open. */
    val body: MessageBody? = null,
    val signer: Signer = Signer(Signer.State.NONE),
    val files: List<OpenedFile> = emptyList(),
    /** False for a message that was only signed, not encrypted. */
    val encrypted: Boolean = true,
    /** The sender's certificate was saved from this message, so mail to them can now be encrypted. */
    val certificateSaved: Boolean = false,
) {
    enum class Outcome {
        READ,

        /** Encrypted, but not to any key on this phone. */
        NOT_FOR_YOU,

        /** You have no key at all yet. */
        NO_KEY,

        /** Damaged or tampered with. */
        BROKEN,

        /** Signed in the ordinary way (the text is readable as it is); the signature itself could not be checked here. */
        SIGNED_UNCHECKED,

        /** Encrypted to the key on a security key: opens when the person taps and presents the key. */
        NEEDS_SECURITY_KEY,

        /** The person closed the security-key prompt; they can try again. */
        SECURITY_KEY_CANCELLED,
    }
}

/**
 * Reading OpenPGP mail: recognising an encrypted message, opening it with your key, and picking up public keys
 * that people send. Handles both forms in use: PGP/MIME (the content travels as an "encrypted.asc" part) and
 * inline (the encrypted block is the message text).
 */
@Singleton
class PgpMail @Inject constructor(
    private val pgp: PgpRepository,
    private val mail: MailRepository,
    private val store: AttachmentStore,
) {
    fun looksEncrypted(message: MessageDetail): Boolean = encryptedPart(message) != null || inlineBlock(message) != null

    suspend fun open(message: MessageDetail): OpenedMail = open(message) { pgp.decrypt(it) }

    /** Opens a message encrypted to a security key: asks for the PIN and the key (see [SecurityKeys]). */
    suspend fun openWithSecurityKey(message: MessageDetail): OpenedMail = open(message) { data ->
        val account = pgp.securityKeyAccountFor(data) ?: throw PgpException.NoMatchingKey(emptyList())
        pgp.decryptWithSecurityKey(account, data, SecurityKeyPurpose.OPEN_MESSAGE)
    }

    @Suppress("SwallowedException") // needing the key, or not wanting to use it now, are outcomes to show, not errors
    private suspend fun open(message: MessageDetail, decrypt: suspend (ByteArray) -> PgpDecrypted): OpenedMail {
        if (!pgp.hasAnyOwnKey()) return OpenedMail(OpenedMail.Outcome.NO_KEY)
        return try {
            val part = encryptedPart(message)
            if (part != null) {
                val opened = decrypt(mail.attachmentBytes(part.id))
                // Inside PGP/MIME is a whole MIME entity: text, formatting and attachments.
                val content = DraftMime.parse(opened.plain)
                OpenedMail(
                    OpenedMail.Outcome.READ,
                    MessageBody(content.html, content.text),
                    signer(opened.signature, message.summary.from.address),
                    content.attachments.map { OpenedFile(it.filename, it.mimeType, it.bytes) },
                )
            } else {
                val opened = decrypt(checkNotNull(inlineBlock(message)).toByteArray())
                val signer = signer(opened.signature, message.summary.from.address)
                OpenedMail(OpenedMail.Outcome.READ, MessageBody(null, opened.plain.toString(Charsets.UTF_8)), signer)
            }
        } catch (e: NeedsSecurityKeyException) {
            OpenedMail(OpenedMail.Outcome.NEEDS_SECURITY_KEY)
        } catch (e: SecurityKeyCancelledException) {
            OpenedMail(OpenedMail.Outcome.SECURITY_KEY_CANCELLED)
        } catch (e: PgpException.NoMatchingKey) {
            MailLog.i(TAG, "encrypted for keys that aren't here: ${e.keyIdsHex.size}")
            OpenedMail(OpenedMail.Outcome.NOT_FOR_YOU)
        } catch (e: PgpException) {
            MailLog.w(TAG, "couldn't open an encrypted message", e)
            OpenedMail(OpenedMail.Outcome.BROKEN)
        } catch (e: java.io.IOException) {
            MailLog.w(TAG, "couldn't fetch the encrypted part", e)
            OpenedMail(OpenedMail.Outcome.BROKEN)
        }
    }

    /** A right signature only says who wrote it if the key is known to be the sender's: keys can carry any name. */
    private suspend fun signer(signature: PgpSignature, from: String): Signer = when (signature) {
        is PgpSignature.Good -> pgp.signerName(signature.fingerprint, from)?.let { Signer(Signer.State.GOOD, it) }
            ?: Signer(Signer.State.OTHER_KEY, Pgp.formatFingerprint(signature.fingerprint))
        is PgpSignature.UnknownKey -> Signer(Signer.State.UNKNOWN)
        PgpSignature.Bad -> Signer(Signer.State.BAD)
        PgpSignature.None -> Signer(Signer.State.NONE)
    }

    /** The attachments to show for an encrypted message: not the two parts that only carry the ciphertext. */
    fun visibleAttachments(message: MessageDetail): List<Attachment> =
        if (encryptedPart(message) == null) message.attachments else message.attachments.filterNot { isPgpPlumbing(it) }

    /** True if the message carries a public key (as a file or pasted into the text) that could be saved. */
    fun offersKey(message: MessageDetail): Boolean = keyFile(message) != null || text(message)?.let(Pgp::armoredPublicKey) != null

    /** Saves the public key(s) the message carries; empty if there turned out to be none. */
    suspend fun saveKeys(message: MessageDetail): List<PgpPublicKey> {
        val file = keyFile(message)
        val data = if (file != null) {
            mail.attachmentBytes(file.id)
        } else {
            text(message)?.let(Pgp::armoredPublicKey)?.toByteArray() ?: return emptyList()
        }
        return pgp.importPublic(data)
    }

    /**
     * Writes a file from inside an encrypted message to the cache (encrypted, if attachments are kept encrypted) and
     * returns the address another app opens it by.
     */
    suspend fun uriFor(messageId: String, file: OpenedFile): android.net.Uri {
        val dir = File(store.root, "${AttachmentStore.OPENED_PREFIX}${messageId.hashCode().toUInt()}")
        // Only the last path segment, with anything but ordinary characters replaced: the name came from the sender.
        val safe = file.name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "file" }
        return store.uriFor(store.save(dir, safe, file.bytes))
    }

    private fun encryptedPart(message: MessageDetail): Attachment? {
        val files = message.attachments
        val marked = files.any { it.mimeType.equals("application/pgp-encrypted", ignoreCase = true) }
        return files.firstOrNull { it.filename.equals("encrypted.asc", ignoreCase = true) }
            ?: files.firstOrNull { marked && it.mimeType.equals("application/octet-stream", ignoreCase = true) }
    }

    private fun isPgpPlumbing(a: Attachment) =
        a.mimeType.equals("application/pgp-encrypted", ignoreCase = true) || a.filename.equals("encrypted.asc", ignoreCase = true) ||
            (a.mimeType.equals("application/octet-stream", ignoreCase = true) && a.filename.isBlank())

    private fun keyFile(message: MessageDetail): Attachment? = message.attachments.firstOrNull { a ->
        val name = a.filename.lowercase()
        a.sizeBytes <= MAX_KEY_BYTES && name != "encrypted.asc" &&
            (a.mimeType.equals("application/pgp-keys", ignoreCase = true) || name.endsWith(".asc") || name.endsWith(".gpg") || name.endsWith(".key"))
    }

    private fun inlineBlock(message: MessageDetail): String? = text(message)?.let(Pgp::armoredMessage)

    private fun text(message: MessageDetail): String? =
        message.body?.let { it.plainText ?: it.html?.let(HtmlSanitizer::toPlainText) }

    private companion object {
        const val TAG = "PgpMail"
        const val MAX_KEY_BYTES = 200_000L
    }
}

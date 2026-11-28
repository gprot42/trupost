package com.example.mail.core.data

import android.content.Context
import com.example.mail.core.common.MailLog
import com.example.mail.core.crypto.Pgp
import com.example.mail.core.crypto.PgpException
import com.example.mail.core.crypto.PgpPublicKey
import com.example.mail.core.crypto.PgpSignature
import com.example.mail.core.html.HtmlSanitizer
import com.example.mail.core.mime.DraftMime
import com.example.mail.core.model.Attachment
import com.example.mail.core.model.MessageBody
import com.example.mail.core.model.MessageDetail
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** A file that was inside an encrypted message. Held in memory; written to the cache only when opened. */
class OpenedFile(val name: String, val mimeType: String, val bytes: ByteArray)

/** What became of trying to read one encrypted message. */
class OpenedMail(
    val outcome: Outcome,
    /** The readable content, when [outcome] is [Outcome.READ]. Never stored: it exists while the conversation is open. */
    val body: MessageBody? = null,
    val signature: PgpSignature = PgpSignature.None,
    val files: List<OpenedFile> = emptyList(),
) {
    enum class Outcome {
        READ,

        /** Encrypted, but not to any key on this phone. */
        NOT_FOR_YOU,

        /** You have no key at all yet. */
        NO_KEY,

        /** Damaged or tampered with. */
        BROKEN,
    }
}

/**
 * Reading OpenPGP mail: recognising an encrypted message, opening it with your key, and picking up public keys
 * that people send. Handles both forms in use: PGP/MIME (the content travels as an "encrypted.asc" part) and
 * inline (the encrypted block is the message text).
 */
@Singleton
class PgpMail @Inject constructor(
    @ApplicationContext private val context: Context,
    private val pgp: PgpRepository,
    private val mail: MailRepository,
) {
    fun looksEncrypted(message: MessageDetail): Boolean = encryptedPart(message) != null || inlineBlock(message) != null

    suspend fun open(message: MessageDetail): OpenedMail {
        if (!pgp.hasAnyOwnKey()) return OpenedMail(OpenedMail.Outcome.NO_KEY)
        return try {
            val part = encryptedPart(message)
            if (part != null) {
                val opened = pgp.decrypt(withContext(Dispatchers.IO) { mail.attachmentFile(part.id).readBytes() })
                // Inside PGP/MIME is a whole MIME entity: text, formatting and attachments.
                val content = DraftMime.parse(opened.plain)
                OpenedMail(
                    OpenedMail.Outcome.READ,
                    MessageBody(content.html, content.text),
                    opened.signature,
                    content.attachments.map { OpenedFile(it.filename, it.mimeType, it.bytes) },
                )
            } else {
                val opened = pgp.decrypt(checkNotNull(inlineBlock(message)).toByteArray())
                OpenedMail(OpenedMail.Outcome.READ, MessageBody(null, opened.plain.toString(Charsets.UTF_8)), opened.signature)
            }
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

    /** The attachments to show for an encrypted message: not the two parts that only carry the ciphertext. */
    fun visibleAttachments(message: MessageDetail): List<Attachment> =
        if (encryptedPart(message) == null) message.attachments else message.attachments.filterNot { isPgpPlumbing(it) }

    /** True if the message carries a public key (as a file or pasted into the text) that could be saved. */
    fun offersKey(message: MessageDetail): Boolean = keyFile(message) != null || text(message)?.let(Pgp::armoredPublicKey) != null

    /** Saves the public key(s) the message carries; empty if there turned out to be none. */
    suspend fun saveKeys(message: MessageDetail): List<PgpPublicKey> {
        val file = keyFile(message)
        val data = if (file != null) {
            withContext(Dispatchers.IO) { mail.attachmentFile(file.id).readBytes() }
        } else {
            text(message)?.let(Pgp::armoredPublicKey)?.toByteArray() ?: return emptyList()
        }
        return pgp.importPublic(data)
    }

    /** Writes a file from inside an encrypted message to the cache so another app can open it. */
    suspend fun fileFor(messageId: String, file: OpenedFile): File = withContext(Dispatchers.IO) {
        val dir = File(context.cacheDir, "attachments/opened-${messageId.hashCode().toUInt()}").apply { mkdirs() }
        // Only the last path segment, with anything but ordinary characters replaced: the name came from the sender.
        val safe = file.name.substringAfterLast('/').substringAfterLast('\\').replace(Regex("[^A-Za-z0-9._ -]"), "_").ifBlank { "file" }
        File(dir, safe).also { it.writeBytes(file.bytes) }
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

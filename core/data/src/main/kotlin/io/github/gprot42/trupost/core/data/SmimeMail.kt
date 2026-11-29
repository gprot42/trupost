package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.common.MailLog
import io.github.gprot42.trupost.core.crypto.Smime
import io.github.gprot42.trupost.core.crypto.SmimeException
import io.github.gprot42.trupost.core.crypto.SmimeKind
import io.github.gprot42.trupost.core.crypto.SmimeVerified
import io.github.gprot42.trupost.core.mime.DraftMime
import io.github.gprot42.trupost.core.mime.SmimeMime
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.MessageBody
import io.github.gprot42.trupost.core.model.MessageDetail
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Reading S/MIME mail. Three shapes arrive:
 * - encrypted: everything is inside a "smime.p7m" attachment, usually signed inside the encryption;
 * - signed with the content inside the signature (also a "smime.p7m"), which some mail apps send;
 * - signed in the ordinary way: readable text plus a "smime.p7s" signature. The signature covers the exact bytes
 *   the sender wrote, so the original is fetched from the server to check it. Offline (or for a provider that can't
 *   give the original) it says so instead. Either way the sender's certificate is collected if an authority the
 *   phone trusts vouches for it, which is what lets you send them encrypted mail afterwards.
 */
@Singleton
class SmimeMail @Inject constructor(
    private val smime: SmimeRepository,
    private val mail: MailRepository,
) {
    fun concerns(message: MessageDetail): Boolean = container(message) != null || signature(message) != null

    /** Carries an S/MIME container, which is usually encrypted (sometimes only signed): answer it encrypted to be safe. */
    fun mayBeEncrypted(message: MessageDetail): Boolean = container(message) != null

    fun visibleAttachments(message: MessageDetail): List<Attachment> = message.attachments.filterNot { isSmimePart(it) }

    suspend fun open(message: MessageDetail): OpenedMail {
        val from = message.summary.from.address
        return try {
            val p7m = container(message)
            if (p7m != null) {
                openContainer(read(p7m), from)
            } else {
                openClearSigned(message, from)
            }
        } catch (e: SmimeException.NoMatchingKey) {
            MailLog.i(TAG, "not for a certificate on this phone: ${e.message}")
            OpenedMail(if (smime.hasAnyOwn()) OpenedMail.Outcome.NOT_FOR_YOU else OpenedMail.Outcome.NO_KEY)
        } catch (e: SmimeException) {
            MailLog.w(TAG, "couldn't open an S/MIME message", e)
            OpenedMail(OpenedMail.Outcome.BROKEN)
        } catch (e: IOException) {
            MailLog.w(TAG, "couldn't fetch the S/MIME part", e)
            OpenedMail(OpenedMail.Outcome.BROKEN)
        }
    }

    /** Checks a clear-signed message against its original; collects the certificate when that can't be done. */
    private suspend fun openClearSigned(message: MessageDetail, from: String): OpenedMail {
        val original = runCatching { mail.rawMessage(message.summary.id) }
            .onFailure { MailLog.w(TAG, "couldn't fetch the original to check its signature", it) }
            .getOrNull()
        val signed = original?.takeIf { "multipart/signed" in SmimeMime.headersOf(it).lowercase() }?.let(SmimeMime::splitSigned)
        if (signed != null) {
            return result(signed.content, signer(Smime.verifyDetached(signed.content, signed.signature), from), encrypted = false)
        }
        val certs = Smime.readCertificates(read(checkNotNull(signature(message))))
        return OpenedMail(OpenedMail.Outcome.SIGNED_UNCHECKED, encrypted = false, certificateSaved = smime.learn(certs, from) != null)
    }

    private suspend fun openContainer(data: ByteArray, from: String): OpenedMail = when (Smime.kind(data)) {
        SmimeKind.ENVELOPED -> readEntity(smime.decrypt(data), from, encrypted = true)
        SmimeKind.SIGNED -> {
            val (content, check) = Smime.verifyOpaque(data)
            result(content, signer(check, from), encrypted = false)
        }
        SmimeKind.CERTS_ONLY -> {
            val saved = smime.learn(Smime.readCertificates(data), from) != null
            OpenedMail(OpenedMail.Outcome.SIGNED_UNCHECKED, encrypted = false, certificateSaved = saved)
        }
        SmimeKind.UNKNOWN -> OpenedMail(OpenedMail.Outcome.BROKEN)
    }

    /** What was inside the encryption: usually a signed entity (either form), sometimes plain content. */
    private suspend fun readEntity(entity: ByteArray, from: String, encrypted: Boolean): OpenedMail {
        val headers = SmimeMime.headersOf(entity)
        val detached = if ("multipart/signed" in headers) SmimeMime.splitSigned(entity) else null
        val opaque = if ("pkcs7-mime" in headers && "signed-data" in headers) SmimeMime.base64Body(entity) else null
        return when {
            detached != null -> result(detached.content, signer(Smime.verifyDetached(detached.content, detached.signature), from), encrypted)
            opaque != null -> {
                val (content, check) = Smime.verifyOpaque(opaque)
                result(content, signer(check, from), encrypted)
            }
            else -> result(entity, Signer(Signer.State.NONE), encrypted)
        }
    }

    private fun result(content: ByteArray, signer: Signer, encrypted: Boolean): OpenedMail {
        val parsed = DraftMime.parse(content)
        return OpenedMail(
            OpenedMail.Outcome.READ,
            MessageBody(parsed.html, parsed.text),
            signer,
            parsed.attachments.map { OpenedFile(it.filename, it.mimeType, it.bytes) },
            encrypted,
        )
    }

    /** A right signature only counts as "from them" if a trusted authority vouches that the certificate is theirs. */
    private suspend fun signer(check: SmimeVerified, from: String): Signer {
        val cert = check.signer
        val name = cert?.info?.emails?.firstOrNull() ?: cert?.info?.subject
        smime.learn(check.certificates, from)
        return when {
            !check.valid -> Signer(Signer.State.BAD)
            cert != null && smime.vouchedFor(cert, check.certificates, from) -> Signer(Signer.State.GOOD, name)
            else -> Signer(Signer.State.UNVOUCHED, name)
        }
    }

    private suspend fun read(part: Attachment): ByteArray = mail.attachmentBytes(part.id)

    private fun container(message: MessageDetail): Attachment? = message.attachments.firstOrNull { a ->
        a.filename.equals("smime.p7m", ignoreCase = true) || a.mimeType.contains("pkcs7-mime", ignoreCase = true)
    }

    private fun signature(message: MessageDetail): Attachment? = message.attachments.firstOrNull { a ->
        a.sizeBytes <= MAX_SIGNATURE_BYTES &&
            (a.filename.equals("smime.p7s", ignoreCase = true) || a.mimeType.contains("pkcs7-signature", ignoreCase = true))
    }

    private fun isSmimePart(a: Attachment) = a.filename.lowercase().let { it == "smime.p7m" || it == "smime.p7s" } ||
        a.mimeType.contains("pkcs7-", ignoreCase = true)

    private companion object {
        const val TAG = "SmimeMail"
        const val MAX_SIGNATURE_BYTES = 200_000L
    }
}

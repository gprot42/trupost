package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.database.dao.TranslationDao
import io.github.gprot42.trupost.core.database.entity.TranslationEntity
import io.github.gprot42.trupost.core.model.MessageDetail
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Remembers the last few translations, so a message translated once opens translated at once the next time, with no
 * second request to the AI.
 *
 * Where it is kept follows your own choices: it sits in the mail database, which is encrypted on the phone when
 * storage encryption is on, and is erased with it. A conversation with an end-to-end encrypted message (OpenPGP or
 * S/MIME) is never remembered: its readable text isn't stored anywhere else on the phone, so its translation isn't
 * either.
 */
@Singleton
class TranslationCache @Inject constructor(private val dao: TranslationDao) {
    suspend fun get(messages: List<MessageDetail>, language: String): String? =
        if (cacheable(messages)) dao.get(key(messages, language)) else null

    suspend fun put(messages: List<MessageDetail>, language: String, text: String, now: Long = System.currentTimeMillis()) {
        if (!cacheable(messages) || text.isBlank()) return
        dao.put(TranslationEntity(key(messages, language), text, now))
        dao.trim(KEEP, now - MAX_AGE_MILLIS)
    }

    suspend fun clear() = dao.clear()

    internal companion object {
        const val KEEP = 30
        const val MAX_AGE_MILLIS = 30L * 24 * 60 * 60 * 1000

        fun cacheable(messages: List<MessageDetail>): Boolean = messages.isNotEmpty() && messages.none(::endToEndEncrypted)

        fun endToEndEncrypted(m: MessageDetail): Boolean {
            val text = m.body?.plainText.orEmpty() + m.body?.html.orEmpty()
            return "-----BEGIN PGP MESSAGE-----" in text ||
                m.attachments.any { a ->
                    val type = a.mimeType.lowercase()
                    "pkcs7-mime" in type || "pgp-encrypted" in type || a.filename.lowercase().let { it.endsWith(".p7m") || it == "encrypted.asc" }
                }
        }

        /** The same messages, text and language give the same key; an edited or longer conversation gives a new one. */
        fun key(messages: List<MessageDetail>, language: String): String {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(language.toByteArray())
            messages.forEach { m ->
                digest.update(0)
                digest.update(m.summary.id.value.toByteArray())
                digest.update(0)
                digest.update((m.body?.html ?: m.body?.plainText ?: m.summary.snippet).toByteArray())
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}

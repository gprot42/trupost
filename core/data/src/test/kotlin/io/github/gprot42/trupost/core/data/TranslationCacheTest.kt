package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.model.AccountId
import io.github.gprot42.trupost.core.model.Attachment
import io.github.gprot42.trupost.core.model.EmailAddress
import io.github.gprot42.trupost.core.model.MessageBody
import io.github.gprot42.trupost.core.model.MessageDetail
import io.github.gprot42.trupost.core.model.MessageId
import io.github.gprot42.trupost.core.model.MessageSummary
import io.github.gprot42.trupost.core.model.ThreadId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class TranslationCacheTest {
    private fun message(text: String, attachments: List<Attachment> = emptyList()) = MessageDetail(
        summary = MessageSummary(
            id = MessageId("m1"), accountId = AccountId("a"), threadId = ThreadId("t"),
            from = EmailAddress("sam@x.test", "Sam"), to = "me@x.test", cc = "", subject = "Ciao", snippet = "",
            receivedAt = Instant.ofEpochSecond(1_700_000_000L), isRead = true, isStarred = false, hasAttachments = false,
        ),
        body = MessageBody(html = null, plainText = text),
        attachments = attachments,
    )

    @Test
    fun `the same text and language give the same key, and a change in either gives another`() {
        val key = TranslationCache.key(listOf(message("Ciao a tutti")), "en")
        assertEquals(key, TranslationCache.key(listOf(message("Ciao a tutti")), "en"))
        assertNotEquals(key, TranslationCache.key(listOf(message("Ciao a tutti")), "de"))
        assertNotEquals(key, TranslationCache.key(listOf(message("Ciao a tutti!")), "en"))
        assertFalse("the key says nothing readable", key.contains("Ciao"))
    }

    @Test
    fun `a conversation with an end-to-end encrypted message is never remembered`() {
        assertTrue(TranslationCache.cacheable(listOf(message("Ciao a tutti"))))
        assertFalse(TranslationCache.cacheable(listOf(message("-----BEGIN PGP MESSAGE-----\nabc\n-----END PGP MESSAGE-----"))))
        val smime = Attachment("a1", MessageId("m1"), "smime.p7m", "application/pkcs7-mime", 10, false, null)
        assertFalse(TranslationCache.cacheable(listOf(message("", listOf(smime)))))
        assertFalse(TranslationCache.cacheable(emptyList()))
    }
}

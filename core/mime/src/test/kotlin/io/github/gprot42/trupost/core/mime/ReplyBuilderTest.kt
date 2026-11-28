package io.github.gprot42.trupost.core.mime

import io.github.gprot42.trupost.core.model.EmailAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class ReplyBuilderTest {
    private val me = setOf("me@x.com")
    private fun a(addr: String) = EmailAddress(addr)

    @Test
    fun `subjects are prefixed once`() {
        assertEquals("Re: Lunch", ReplyBuilder.replySubject("Lunch"))
        assertEquals("RE: Lunch", ReplyBuilder.replySubject("RE: Lunch"))
        assertEquals("Fwd: Lunch", ReplyBuilder.forwardSubject("Lunch"))
        assertEquals("Fw: Lunch", ReplyBuilder.forwardSubject("Fw: Lunch"))
    }

    @Test
    fun `reply goes to reply-to when present`() {
        val o = ReplyBuilder.Original(a("noreply@shop.x"), listOf(a("help@shop.x")), listOf(a("me@x.com")), emptyList())
        assertEquals(listOf(a("help@shop.x")), ReplyBuilder.recipients(o, me, replyAll = false).to)
    }

    @Test
    fun `reply all excludes me and duplicates`() {
        val o = ReplyBuilder.Original(
            from = a("alice@x.com"), replyTo = emptyList(),
            to = listOf(a("ME@x.com"), a("bob@x.com"), a("Alice@x.com")),
            cc = listOf(a("carol@x.com"), a("bob@x.com"), a("me@x.com")),
        )
        val r = ReplyBuilder.recipients(o, me, replyAll = true)
        assertEquals(listOf("alice@x.com", "bob@x.com"), r.to.map { it.address })
        assertEquals(listOf("carol@x.com"), r.cc.map { it.address })
    }

    @Test
    fun `replying to my own sent message goes to its recipients`() {
        val o = ReplyBuilder.Original(a("me@x.com"), emptyList(), listOf(a("alice@x.com")), emptyList())
        assertEquals(listOf(a("alice@x.com")), ReplyBuilder.recipients(o, me, replyAll = false).to)
    }

    @Test
    fun `references chain keeps order and drops junk`() {
        assertEquals(
            listOf("<a@x>", "<b@x>", "<c@x>"),
            ReplyBuilder.references("<a@x>  <b@x> junk", "<c@x>"),
        )
    }

    @Test
    fun `quote prefixes every line`() {
        val q = ReplyBuilder.quote("hi\nthere", EmailAddress("a@x.com", "Alice"), "Nov 24")
        assertEquals("\n\nOn Nov 24, Alice wrote:\n> hi\n> there\n", q)
    }
}

package io.github.gprot42.trupost.core.mime

import org.junit.Assert.assertEquals
import org.junit.Test

class MailtoLinkTest {
    @Test
    fun `address, subject and body`() {
        val l = MailtoLink.parse("mailto:sam@x.test?subject=Hello%20there&body=Line%201%0D%0ALine%202")
        assertEquals(listOf("sam@x.test"), l.to)
        assertEquals("Hello there", l.subject)
        assertEquals("Line 1\nLine 2", l.body)
    }

    @Test
    fun `several recipients, cc and bcc, case-insensitive field names`() {
        val l = MailtoLink.parse("MAILTO:a@x.test,b@x.test?CC=c@x.test&bcc=d@x.test&to=e@x.test")
        assertEquals(listOf("a@x.test", "b@x.test", "e@x.test"), l.to)
        assertEquals(listOf("c@x.test"), l.cc)
        assertEquals(listOf("d@x.test"), l.bcc)
    }

    @Test
    fun `plus is a plus sign, not a space`() {
        assertEquals(listOf("me+tag@x.test"), MailtoLink.parse("mailto:me+tag@x.test").to)
    }

    @Test
    fun `a subject cannot add header lines`() {
        assertEquals("Hi Bcc: evil@x.test", MailtoLink.parse("mailto:a@x.test?subject=Hi%0ABcc:%20evil@x.test").subject)
    }

    @Test
    fun `empty and malformed links give an empty draft`() {
        assertEquals(MailtoLink(), MailtoLink.parse("mailto:"))
        assertEquals(listOf("a@x.test"), MailtoLink.parse("mailto:a@x.test?subject=%ZZ").to)
    }
}

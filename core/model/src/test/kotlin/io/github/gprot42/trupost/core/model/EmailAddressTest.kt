package io.github.gprot42.trupost.core.model

import org.junit.Assert.assertEquals
import org.junit.Test

class EmailAddressTest {

    @Test
    fun `parses name and address`() {
        assertEquals(EmailAddress("a@x.com", "Alice"), EmailAddress.parseOne("Alice <a@x.com>"))
    }

    @Test
    fun `parses bare address`() {
        assertEquals(EmailAddress("a@x.com"), EmailAddress.parseOne("  a@x.com "))
    }

    @Test
    fun `quoted name with comma does not split`() {
        val list = EmailAddress.parseList("\"Doe, Jane\" <jane@x.com>, bob@y.com, Carol <c@z.com>")
        assertEquals(
            listOf(EmailAddress("jane@x.com", "Doe, Jane"), EmailAddress("bob@y.com"), EmailAddress("c@z.com", "Carol")),
            list,
        )
    }

    @Test
    fun `escaped quotes are unescaped`() {
        assertEquals("Jane \"JJ\" Doe", EmailAddress.parseOne("\"Jane \\\"JJ\\\" Doe\" <j@x.com>")?.name)
    }

    @Test
    fun `display name falls back to address`() {
        assertEquals("a@x.com", EmailAddress("a@x.com", " ").displayName)
    }

    @Test
    fun `null and empty headers give empty list`() {
        assertEquals(emptyList<EmailAddress>(), EmailAddress.parseList(null))
        assertEquals(emptyList<EmailAddress>(), EmailAddress.parseList(" , "))
    }

    @Test
    fun `a name that is a different address shows the real address`() {
        assertEquals("x@evil.test", EmailAddress("x@evil.test", "service@paypal.com").displayName)
        assertEquals("x@evil.test", EmailAddress("x@evil.test", "PayPal (service@paypal.com)").displayName)
        assertEquals("a@x.com", EmailAddress("a@x.com", "a@x.com").displayName) // same address is fine
        assertEquals("Alice", EmailAddress("a@x.com", "Alice").displayName)
    }

    @Test
    fun `names are written so they read back unchanged`() {
        val people = listOf(
            EmailAddress("j@x.com", "Doe, Jane"), EmailAddress("b@x.com", "Bo \"B\" \\ Li"), EmailAddress("a@x.com", "Alice"), EmailAddress("n@x.com", null),
        )
        assertEquals(people, EmailAddress.parseList(people.joinToString(", ") { it.formatted() }))
        assertEquals("Alice <a@x.com>", EmailAddress("a@x.com", "Alice").formatted())
    }
}

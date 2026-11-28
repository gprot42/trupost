package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.model.EmailAddress
import org.junit.Assert.assertEquals
import org.junit.Test

class RecipientMatcherTest {
    private val ranked = RecipientMatcher.rank(
        received = listOf(
            Triple("news@shop.test", "Shop News", 40),
            Triple("rosa@club.test", "Rosa Lindqvist", 3),
            Triple("no-reply@bank.test", "Bank", 50),
            Triple("me@home.test", "Me", 9),
        ),
        sentLines = listOf("Rosa Lindqvist <rosa@club.test>, ", "Sam Okafor <sam@work.test>, rosa@club.test", "Sam Okafor <sam@work.test>"),
        own = setOf("me@home.test"),
    )

    @Test
    fun `people you write to come first, and your own and no-reply addresses never appear`() {
        assertEquals(listOf("news@shop.test", "rosa@club.test", "sam@work.test"), ranked.map { it.address })
        assertEquals(13, ranked.first { it.address == "rosa@club.test" }.score) // 3 received + 2 sent × 5
    }

    @Test
    fun `matches start of address, domain or any name word`() {
        assertEquals(listOf("sam@work.test"), RecipientMatcher.match(ranked, "oka", emptySet()).map { it.address })
        assertEquals(listOf("sam@work.test"), RecipientMatcher.match(ranked, "work", emptySet()).map { it.address })
        assertEquals(listOf("rosa@club.test"), RecipientMatcher.match(ranked, "ROS", emptySet()).map { it.address })
        assertEquals(emptyList<String>(), RecipientMatcher.match(ranked, "osa", emptySet()).map { it.address })
    }

    @Test
    fun `addresses already in the field are not suggested again`() {
        assertEquals(emptyList<String>(), RecipientMatcher.match(ranked, "rosa", setOf("rosa@club.test")))
    }

    @Test
    fun `a name that is a different address is dropped`() {
        val c = RecipientMatcher.rank(listOf(Triple("x@evil.test", "service@paypal.com", 1)), emptyList(), emptySet()).single()
        assertEquals(null, c.name)
    }

    @Test
    fun `formatted names survive the recipient line parser`() {
        val line = RecipientMatcher.format(Contact("jane@x.test", "Doe, Jane", 1)) + ", " + RecipientMatcher.format(Contact("bo@x.test", null, 1))
        assertEquals(listOf(EmailAddress("jane@x.test", "Doe, Jane"), EmailAddress("bo@x.test")), EmailAddress.parseList(line))
    }

    @Test
    fun `phone contacts are suggested after people you mail, and their names win`() {
        val ranked = RecipientMatcher.rank(
            received = listOf(Triple("ana@example.org", "ANA P (via Lists)", 3)),
            sentLines = emptyList(),
            own = setOf("me@example.org"),
            phone = listOf("Ana@Example.org" to "Ana Pereira", "new@example.org" to "New Person", "me@example.org" to "Me", "not-an-address" to "X"),
        )
        assertEquals(listOf("ana@example.org", "new@example.org"), ranked.map { it.address })
        assertEquals("Ana Pereira", ranked.first().name)
        assertEquals("New Person", RecipientMatcher.match(ranked, "new", emptySet()).single().name)
    }
}

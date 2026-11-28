package io.github.gprot42.trupost.core.ai

import org.junit.Assert.assertEquals
import org.junit.Test

class DraftTextTest {
    private val reply = "Sounds good\n\n-- \nDev\n\nOn Nov 25, Kim wrote:\n> Lunch?"

    @Test
    fun `own text stops at the signature, a quote or a forwarded block`() {
        assertEquals("Sounds good", DraftText.own(reply))
        assertEquals("", DraftText.own("\n\nOn Nov 25, Kim wrote:\n> Lunch?"))
        assertEquals("FYI", DraftText.own("FYI\n\n---------- Forwarded message ---------\nFrom: a@x.test"))
        assertEquals("Just my words -- with dashes", DraftText.own("Just my words -- with dashes"))
    }

    @Test
    fun `replacing keeps the signature and quote untouched`() {
        assertEquals("Yes, noon works.\n\n-- \nDev\n\nOn Nov 25, Kim wrote:\n> Lunch?", DraftText.replaceOwn(reply, "Yes, noon works.\n"))
        assertEquals("Hello", DraftText.replaceOwn("", " Hello "))
    }
}

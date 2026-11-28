package io.github.gprot42.trupost.feature.compose

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SignatureSwapTest {
    private val work = "\n\n-- \nAlex, Example Ltd"
    private val home = "\n\n-- \nAlex"

    @Test
    fun `an untouched message takes the new sender's signature`() {
        assertEquals(home, swapSignature(work, null, work, home))
        assertEquals(home, swapSignature("", null, "", home))
        assertEquals("", swapSignature(work, null, work, ""))
    }

    @Test
    fun `the writer's words stay and only their own signature changes, not a quoted one`() {
        val body = "See you then.$work\n\nOn Monday Sam wrote:\n> ok$work"
        assertEquals("See you then.$home\n\nOn Monday Sam wrote:\n> ok$work", swapSignature(body, null, work, home))
    }

    @Test
    fun `nothing changes when the signatures match, the old one was edited away, or the text is formatted`() {
        assertNull(swapSignature("Hi$work", null, work, work))
        assertNull(swapSignature("Hi\n\n-- \nAlex (on holiday)", null, work, home))
        assertNull(swapSignature("Hi$work", "<p>Hi</p>", work, home))
        assertNull(swapSignature("Hi there", null, "", home))
    }
}

package io.github.gprot42.trupost.core.designsystem

import io.github.gprot42.trupost.core.designsystem.component.senderInitial
import org.junit.Assert.assertEquals
import org.junit.Test

class SenderPictureTest {
    @Test
    fun `the initial is the first letter or digit, in capitals`() {
        assertEquals("R", senderInitial("rosa Lindqvist"))
        assertEquals("S", senderInitial("\"service@paypal.example\""))
        assertEquals("4", senderInitial("  42 Labs"))
        assertEquals("É", senderInitial("élodie"))
        assertEquals("?", senderInitial(" … "))
        assertEquals("?", senderInitial(""))
    }
}

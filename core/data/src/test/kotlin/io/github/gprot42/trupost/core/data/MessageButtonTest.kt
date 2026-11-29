package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.data.MessageButton.ARCHIVE
import io.github.gprot42.trupost.core.data.MessageButton.DELETE
import io.github.gprot42.trupost.core.data.MessageButton.FORWARD
import io.github.gprot42.trupost.core.data.MessageButton.REPLY
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageButtonTest {
    @Test
    fun `nothing stored gives delete, reply, forward, archive`() {
        assertEquals(listOf(DELETE, REPLY, FORWARD, ARCHIVE), MessageButton.parse(null))
    }

    @Test
    fun `a chosen order is kept`() {
        assertEquals(listOf(REPLY, FORWARD, ARCHIVE, DELETE), MessageButton.parse("REPLY,FORWARD,ARCHIVE,DELETE"))
    }

    @Test
    fun `no button is ever lost, unknown and repeated names are ignored`() {
        assertEquals(listOf(ARCHIVE, REPLY, DELETE, FORWARD), MessageButton.parse("ARCHIVE, SNOOZE,REPLY,ARCHIVE"))
    }

    @Test
    fun `notifications follow the button order, without Forward`() {
        assertEquals(listOf(DELETE, REPLY, ARCHIVE), notificationActions(listOf(DELETE, REPLY, FORWARD, ARCHIVE)))
        assertEquals(listOf(ARCHIVE, REPLY, DELETE), notificationActions(listOf(ARCHIVE, FORWARD, REPLY, DELETE)))
    }
}

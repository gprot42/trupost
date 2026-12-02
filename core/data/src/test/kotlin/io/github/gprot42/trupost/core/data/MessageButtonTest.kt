package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.data.MessageButton.ARCHIVE
import io.github.gprot42.trupost.core.data.MessageButton.DELETE
import io.github.gprot42.trupost.core.data.MessageButton.FORWARD
import io.github.gprot42.trupost.core.data.MessageButton.REPLY
import org.junit.Assert.assertEquals
import org.junit.Test

class MessageButtonTest {
    @Test
    fun `nothing stored gives reply, forward, archive, delete`() {
        assertEquals(listOf(REPLY, FORWARD, ARCHIVE, DELETE), MessageButton.parse(null))
    }

    @Test
    fun `a chosen order is kept`() {
        assertEquals(listOf(REPLY, FORWARD, ARCHIVE, DELETE), MessageButton.parse("REPLY,FORWARD,ARCHIVE,DELETE"))
    }

    @Test
    fun `no button is ever lost, unknown and repeated names are ignored`() {
        assertEquals(listOf(ARCHIVE, REPLY, FORWARD, DELETE), MessageButton.parse("ARCHIVE, SNOOZE,REPLY,ARCHIVE"))
    }

    @Test
    fun `notifications follow the button order, without Forward`() {
        assertEquals(listOf(DELETE, REPLY, ARCHIVE), notificationActions(listOf(DELETE, REPLY, FORWARD, ARCHIVE)))
        assertEquals(listOf(ARCHIVE, REPLY, DELETE), notificationActions(listOf(ARCHIVE, FORWARD, REPLY, DELETE)))
    }

    @Test
    fun `the notifications reminder stays away for two days after an update`() {
        val day = 24 * 60 * 60 * 1000L
        assertEquals(true, withinQuietPeriod(updatedAt = 0, now = day))
        assertEquals(true, withinQuietPeriod(updatedAt = 0, now = 2 * day - 1))
        assertEquals(false, withinQuietPeriod(updatedAt = 0, now = 2 * day))
        assertEquals("a clock set back doesn't hide it for ever", false, withinQuietPeriod(updatedAt = day, now = 0))
    }
}

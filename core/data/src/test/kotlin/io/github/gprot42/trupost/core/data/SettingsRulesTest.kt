package io.github.gprot42.trupost.core.data

import io.github.gprot42.trupost.core.model.ThreadId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsRulesTest {
    private val list = listOf("a", "b", "c").map(::ThreadId)

    @Test
    fun `after archiving, newer is the one above and older the one below`() {
        assertEquals(ThreadId("a"), OpenedFromList.neighbour(list, ThreadId("b"), AfterThreadAction.NEWER))
        assertEquals(ThreadId("c"), OpenedFromList.neighbour(list, ThreadId("b"), AfterThreadAction.OLDER))
        assertNull(OpenedFromList.neighbour(list, ThreadId("b"), AfterThreadAction.LIST))
    }

    @Test
    fun `at either end of the list, or opened from elsewhere, it goes back`() {
        assertNull(OpenedFromList.neighbour(list, ThreadId("a"), AfterThreadAction.NEWER))
        assertNull(OpenedFromList.neighbour(list, ThreadId("c"), AfterThreadAction.OLDER))
        assertNull(OpenedFromList.neighbour(list, ThreadId("not-in-inbox"), AfterThreadAction.OLDER))
    }

    @Test
    fun `an account's own notification choice overrides the one for all accounts`() {
        val s = MailSettings(notifyMode = NotifyMode.ALL, accountNotify = mapOf("work" to NotifyMode.OFF))
        assertEquals(NotifyMode.OFF, s.notifyModeFor("work"))
        assertEquals(NotifyMode.ALL, s.notifyModeFor("home"))
    }

    @Test
    fun `remote images load only when always on or the sender is trusted, ignoring case`() {
        val ask = MailSettings(imageSenders = setOf("news@shop.test"))
        assertTrue(ask.loadsImagesFrom("News@Shop.test"))
        assertFalse(ask.loadsImagesFrom("someone@else.test"))
        assertTrue(MailSettings(remoteImages = RemoteImages.ALWAYS).loadsImagesFrom("someone@else.test"))
    }
}

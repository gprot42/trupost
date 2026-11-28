package io.github.gprot42.trupost.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

class RulesLogicTest {
    private val zone = ZoneId.of("Europe/Lisbon")
    private fun at(s: String) = ZonedDateTime.of(java.time.LocalDateTime.parse(s), zone)

    @Test
    fun `wednesday morning offers every preset at sensible times`() {
        val now = at("2026-11-25T09:20") // Wednesday
        val c = TimeChoices.available(now).toMap()
        assertEquals(at("2026-11-25T12:00"), c[TimeChoice.LATER_TODAY])
        assertEquals(at("2026-11-25T19:00"), c[TimeChoice.THIS_EVENING])
        assertEquals(at("2026-11-26T08:00"), c[TimeChoice.TOMORROW])
        assertEquals(at("2026-11-28T09:00"), c[TimeChoice.THIS_WEEKEND])
        assertEquals(at("2026-11-30T08:00"), c[TimeChoice.NEXT_WEEK])
    }

    @Test
    fun `late evening hides same-day options`() {
        val c = TimeChoices.available(at("2026-11-25T21:30")).toMap()
        assertNull(c[TimeChoice.LATER_TODAY])
        assertNull(c[TimeChoice.THIS_EVENING])
        assertEquals(at("2026-11-26T08:00"), c[TimeChoice.TOMORROW])
    }

    @Test
    fun `weekend hides this weekend`() {
        assertNull(TimeChoices.at(TimeChoice.THIS_WEEKEND, at("2026-11-28T10:00")))
        assertEquals(at("2026-11-30T08:00"), TimeChoices.at(TimeChoice.NEXT_WEEK, at("2026-11-29T10:00")))
    }

    @Test
    fun `quiet hours wrap past midnight`() {
        assertTrue(QuietHours.contains(22, 7, LocalTime.of(23, 30)))
        assertTrue(QuietHours.contains(22, 7, LocalTime.of(6, 59)))
        assertFalse(QuietHours.contains(22, 7, LocalTime.of(7, 0)))
        assertTrue(QuietHours.contains(13, 14, LocalTime.of(13, 15)))
        assertFalse(QuietHours.contains(9, 9, LocalTime.of(9, 0)))
    }

    @Test
    fun `one click needs https and the post header`() {
        val o = UnsubscribeOptions.parse(
            "<mailto:leave@list.test?subject=stop>, <https://list.test/u/abc>",
            "List-Unsubscribe=One-Click",
        )!!
        assertEquals("https://list.test/u/abc", o.oneClickUrl)
        assertEquals(UnsubscribeOptions.Method.ONE_CLICK, o.best)
        assertEquals("stop", o.mailto?.subject)
    }

    @Test
    fun `plain http is never one click`() {
        val o = UnsubscribeOptions.parse("<http://list.test/u>", "List-Unsubscribe=One-Click")!!
        assertNull(o.oneClickUrl)
        assertEquals(UnsubscribeOptions.Method.WEB, o.best)
    }

    @Test
    fun `mailto only and garbage`() {
        val o = UnsubscribeOptions.parse("<mailto:unsub%2Bx@list.test>", null)!!
        assertEquals("unsub+x@list.test", o.mailto?.address)
        assertEquals(UnsubscribeOptions.Method.EMAIL, o.best)
        assertNull(UnsubscribeOptions.parse("not a header", null))
        assertNull(UnsubscribeOptions.parse("<javascript:alert(1)>", null))
    }

    private fun msg(id: String, from: String, thread: String = id, read: Boolean = false) =
        io.github.gprot42.trupost.core.database.entity.MessageEntity(id, "a", thread, id, from, null, "", "s", "", 0, read, false, false)

    @Test
    fun `notification filter respects read, blocked, muted, screener and VIP rules`() {
        val all = listOf(
            msg("1", "friend@x.com"),
            msg("2", "friend@x.com", read = true),
            msg("3", "spam@x.com"),
            msg("4", "list@x.com", thread = "muted-thread"),
            msg("5", "stranger@x.com"),
            msg("6", "me@x.com"),
            msg("7", "Boss@X.com"),
        )
        fun pick(mode: NotifyMode, screener: Boolean) = NotifyFilter.select(
            all, mode, screener,
            allowed = setOf("friend@x.com", "boss@x.com", "list@x.com"),
            vips = setOf("boss@x.com"),
            blocked = setOf("spam@x.com"),
            muted = setOf("muted-thread"),
            ownAddresses = setOf("me@x.com"),
        ).map { it.id }
        assertEquals(listOf("1", "5", "7"), pick(NotifyMode.ALL, screener = false))
        assertEquals(listOf("1", "7"), pick(NotifyMode.ALL, screener = true))
        assertEquals(listOf("7"), pick(NotifyMode.VIP_ONLY, screener = false))
        assertEquals(emptyList<String>(), pick(NotifyMode.OFF, screener = false))
    }

    @Test
    fun `one click request is a form POST`() {
        val r = Unsubscriber.oneClickRequest("https://list.test/u/abc")
        assertEquals("POST", r.method)
        val buf = okio.Buffer().also { r.body!!.writeTo(it) }
        assertEquals("List-Unsubscribe=One-Click", buf.readUtf8())
        assertEquals("application/x-www-form-urlencoded", r.body!!.contentType()!!.toString())
    }
}

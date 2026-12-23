package io.github.gprot42.trupost.core.mime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class CalendarInviteTest {
    private val zone = ZoneId.of("Europe/Lisbon")

    private val request = listOf(
        "BEGIN:VCALENDAR", "METHOD:REQUEST", "VERSION:2.0",
        "BEGIN:VEVENT",
        "UID:abc-123@studio.example",
        "SEQUENCE:2",
        "DTSTART;TZID=America/New_York:20261203T100000",
        "DTEND;TZID=America/New_York:20261203T110000",
        "SUMMARY:Design review\\, round 2",
        "LOCATION:Room 4\\; second floor",
        "ORGANIZER;CN=\"Natarajan: Priya\":mailto:priya@studio.example",
        "ATTENDEE;PARTSTAT=NEEDS-ACTION;CN=You:mailto:you@demo.example",
        "ATTENDEE;PARTSTAT=ACCEPTED:MAILTO:sam@studio.example",
        "DESCRIPTION:A long line that is folded",
        "  across two lines",
        "BEGIN:VALARM", "TRIGGER:-PT15M", "SUMMARY:Reminder", "END:VALARM",
        "END:VEVENT", "END:VCALENDAR",
    ).joinToString("\r\n")

    @Test
    fun `reads an invitation, including a named time zone and a quoted organiser name`() {
        val invite = CalendarInvite.parse(request, zone)!!
        assertTrue(invite.isRequest)
        assertEquals("abc-123@studio.example", invite.uid)
        assertEquals(2, invite.sequence)
        assertEquals("Design review, round 2", invite.summary)
        assertEquals("Room 4; second floor", invite.location)
        assertEquals(Instant.parse("2026-12-03T15:00:00Z"), invite.start)
        assertEquals(Instant.parse("2026-12-03T16:00:00Z"), invite.end)
        assertFalse(invite.allDay)
        assertEquals("priya@studio.example", invite.organizerEmail)
        assertEquals("Natarajan: Priya", invite.organizerName)
        assertEquals(listOf("you@demo.example", "sam@studio.example"), invite.attendees)
    }

    @Test
    fun `the reply names only this attendee, repeats the event's identity and dates, and uses CRLF`() {
        val reply = CalendarInvite.parse(request, zone)!!
            .reply(InviteAnswer.ACCEPT, "you@demo.example", "Doe, Jo", now = Instant.parse("2026-11-25T10:00:00Z"))
        val lines = reply.split("\r\n")
        assertTrue("METHOD:REPLY" in lines)
        assertTrue("UID:abc-123@studio.example" in lines)
        assertTrue("SEQUENCE:2" in lines)
        assertTrue("DTSTAMP:20261125T100000Z" in lines)
        assertTrue("DTSTART;TZID=America/New_York:20261203T100000" in lines)
        assertTrue("ORGANIZER:mailto:priya@studio.example" in lines)
        assertTrue("ATTENDEE;PARTSTAT=ACCEPTED;CN=\"Doe, Jo\":mailto:you@demo.example" in lines)
        assertEquals(1, lines.count { it.startsWith("ATTENDEE") })
        assertFalse(reply.contains("VALARM"))
        assertTrue(reply.endsWith("END:VCALENDAR\r\n"))
    }

    @Test
    fun `a counter-proposal keeps the event's identity and length and moves its time`() {
        val invite = CalendarInvite.parse(request, zone)!!
        val length = java.time.Duration.between(invite.start, invite.end)
        val newStart = Instant.parse("2026-12-04T15:30:00Z")
        val lines = invite.counter(newStart, "you@demo.example", "Jo", now = Instant.parse("2026-11-25T10:00:00Z")).split("\r\n")
        assertTrue("METHOD:COUNTER" in lines)
        assertTrue("UID:abc-123@studio.example" in lines)
        assertTrue("SEQUENCE:2" in lines)
        assertTrue("DTSTART:20261204T153000Z" in lines)
        assertEquals(1, lines.count { it.startsWith("DTSTART") })
        val stamp = java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(java.time.ZoneOffset.UTC)
        assertTrue("DTEND:${stamp.format(newStart.plus(length))}" in lines)
        assertTrue("ORGANIZER:mailto:priya@studio.example" in lines)
        assertTrue("ATTENDEE;PARTSTAT=TENTATIVE;CN=Jo:mailto:you@demo.example" in lines)
    }

    @Test
    fun `all-day, UTC and cancelled events`() {
        val allDay = CalendarInvite.parse("BEGIN:VEVENT\nUID:1\nDTSTART;VALUE=DATE:20261224\nEND:VEVENT", zone)!!
        assertTrue(allDay.allDay)
        assertEquals(Instant.parse("2026-12-24T00:00:00Z"), allDay.start)
        val utc = CalendarInvite.parse("METHOD:CANCEL\nBEGIN:VEVENT\nUID:2\nDTSTART:20261203T150000Z\nEND:VEVENT", zone)!!
        assertEquals(Instant.parse("2026-12-03T15:00:00Z"), utc.start)
        assertTrue(utc.isCancelled)
    }

    @Test
    fun `text that isn't an event gives nothing, without throwing`() {
        assertNull(CalendarInvite.parse("hello"))
        assertNull(CalendarInvite.parse("BEGIN:VEVENT\nSUMMARY:no uid\nEND:VEVENT"))
        assertNull(CalendarInvite.parse(""))
    }

    @Test
    fun `Outlook's own time zone names are understood`() {
        fun start(tz: String) = CalendarInvite.parse("BEGIN:VEVENT\nUID:1\nDTSTART;TZID=$tz:20261203T100000\nEND:VEVENT", zone)!!.start
        assertEquals(java.time.Instant.parse("2026-12-03T18:00:00Z"), start("Pacific Standard Time"))
        assertEquals(java.time.Instant.parse("2026-12-03T09:00:00Z"), start("\"W. Europe Standard Time\""))
        assertEquals(java.time.Instant.parse("2026-12-03T09:00:00Z"), start("/example.org/2024/Europe/Berlin"))
        assertEquals("unknown names are read as local time", java.time.Instant.parse("2026-12-03T10:00:00Z"), start("Somewhere"))
    }
}

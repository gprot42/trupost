package io.github.gprot42.trupost.core.data

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class FollowUpChoicesTest {
    private val zone = ZoneId.of("Europe/London")

    private fun at(text: String) = ZonedDateTime.of(java.time.LocalDateTime.parse(text), zone)

    @Test
    fun `on a Monday every choice is its own day, mornings, in order`() {
        val choices = FollowUpChoices.available(at("2026-11-30T15:20"))
        assertEquals(
            listOf(
                FollowUpChoice.TOMORROW to at("2026-12-01T09:00"),
                FollowUpChoice.IN_THREE_DAYS to at("2026-12-03T09:00"),
                FollowUpChoice.FRIDAY to at("2026-12-04T09:00"),
                FollowUpChoice.NEXT_WEEK to at("2026-12-07T09:00"),
            ),
            choices,
        )
    }

    @Test
    fun `on a Thursday, Friday is tomorrow so it isn't listed twice`() {
        val choices = FollowUpChoices.available(at("2026-12-03T10:00")).map { it.first }
        assertEquals(listOf(FollowUpChoice.TOMORROW, FollowUpChoice.IN_THREE_DAYS, FollowUpChoice.NEXT_WEEK), choices)
    }

    @Test
    fun `on a Friday, Friday means next week's`() {
        val friday = FollowUpChoices.available(at("2026-12-04T10:00")).first { it.first == FollowUpChoice.FRIDAY }.second
        assertEquals(at("2026-12-11T09:00"), friday)
    }
}

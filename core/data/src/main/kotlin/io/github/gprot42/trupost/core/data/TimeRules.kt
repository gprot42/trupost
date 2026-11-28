package io.github.gprot42.trupost.core.data

import java.time.DayOfWeek
import java.time.LocalTime
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

enum class TimeChoice { LATER_TODAY, THIS_EVENING, TOMORROW, THIS_WEEKEND, NEXT_WEEK }

/** Snooze / send-later presets. Pure functions of "now" so they're easy to test across time zones. */
object TimeChoices {
    private val MORNING = LocalTime.of(8, 0)
    private val EVENING = LocalTime.of(19, 0)
    private val WEEKEND_MORNING = LocalTime.of(9, 0)

    /** The presets that make sense right now, with their exact times. */
    fun available(now: ZonedDateTime): List<Pair<TimeChoice, ZonedDateTime>> = TimeChoice.entries.mapNotNull { c -> at(c, now)?.let { c to it } }

    fun at(choice: TimeChoice, now: ZonedDateTime): ZonedDateTime? = when (choice) {
        // Three hours from now, on the hour; only if that's still today and before the evening option.
        TimeChoice.LATER_TODAY -> now.plusHours(3).truncatedTo(ChronoUnit.HOURS)
            .takeIf { it.toLocalDate() == now.toLocalDate() && it.toLocalTime() < EVENING }
        TimeChoice.THIS_EVENING -> now.with(EVENING).takeIf { now.toLocalTime() < EVENING.minusHours(1) }
        TimeChoice.TOMORROW -> now.plusDays(1).with(MORNING)
        // Next Saturday morning; hidden at the weekend itself.
        TimeChoice.THIS_WEEKEND -> if (now.dayOfWeek == DayOfWeek.SATURDAY || now.dayOfWeek == DayOfWeek.SUNDAY) {
            null
        } else {
            now.with(TemporalAdjusters.next(DayOfWeek.SATURDAY)).with(WEEKEND_MORNING)
        }
        TimeChoice.NEXT_WEEK -> now.with(TemporalAdjusters.next(DayOfWeek.MONDAY)).with(MORNING)
    }
}

object QuietHours {
    /** True if [time] falls in [start, end), where the window may wrap past midnight (22:00–07:00). */
    fun contains(start: Int, end: Int, time: LocalTime): Boolean {
        val h = time.hour
        return when {
            start == end -> false
            start < end -> h in start until end
            else -> h >= start || h < end
        }
    }
}

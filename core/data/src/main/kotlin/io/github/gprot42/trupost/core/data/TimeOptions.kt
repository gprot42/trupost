package io.github.gprot42.trupost.core.data

import java.time.ZoneId
import java.time.ZonedDateTime

/** The presets for "now", as (TimeChoice name, epoch millis) pairs for the UI. */
fun currentTimePresets(now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())): List<Pair<String, Long>> =
    TimeChoices.available(now).map { (choice, at) -> choice.name to at.toInstant().toEpochMilli() }

/** The follow-up reminder presets for "now", as (FollowUpChoice name, epoch millis) pairs. */
fun currentFollowUpPresets(now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())): List<Pair<String, Long>> =
    FollowUpChoices.available(now).map { (choice, at) -> choice.name to at.toInstant().toEpochMilli() }

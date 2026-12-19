package com.emmanueldebrah.padelbuddy.social

import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * When this session next starts or is under way, relative to [now]. A weekly
 * session repeats at the same local time in its own time zone, so 7pm stays
 * 7pm across clock changes. Null when a one-off session is over.
 */
fun Session.nextOccurrence(now: Instant): Instant? {
    val length = durationMinutes.minutes
    if (now < startsAt + length) return startsAt
    if (recurrence != Recurrence.WEEKLY) return null

    val zone = TimeZone.of(timeZone)
    val first = startsAt.toLocalDateTime(zone)
    val today = now.toLocalDateTime(zone).date
    val weeksPassed = first.date.daysUntil(today) / 7
    var date = first.date.plus(weeksPassed * 7, DateTimeUnit.DAY)
    repeat(3) {
        val start = LocalDateTime(date, first.time).toInstant(zone)
        if (now < start + length) return start
        date = date.plus(7, DateTimeUnit.DAY)
    }
    return null
}

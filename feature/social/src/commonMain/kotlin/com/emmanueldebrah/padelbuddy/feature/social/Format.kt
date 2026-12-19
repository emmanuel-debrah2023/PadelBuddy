package com.emmanueldebrah.padelbuddy.feature.social

import com.emmanueldebrah.padelbuddy.social.Member
import kotlin.time.Instant
import kotlinx.datetime.DayOfWeek
import kotlinx.datetime.Month
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

internal const val PLAYER_X = "Player X"

/** "Tue 15 Dec, 19:00" in [zone]. */
internal fun formatWhen(instant: Instant, zone: TimeZone): String {
    val t = instant.toLocalDateTime(zone)
    return "${dayName(t.dayOfWeek)} ${t.day} ${monthName(t.month)}, ${twoDigits(t.hour)}:${twoDigits(t.minute)}"
}

internal fun dayName(day: DayOfWeek): String = when (day) {
    DayOfWeek.MONDAY -> "Mon"
    DayOfWeek.TUESDAY -> "Tue"
    DayOfWeek.WEDNESDAY -> "Wed"
    DayOfWeek.THURSDAY -> "Thu"
    DayOfWeek.FRIDAY -> "Fri"
    DayOfWeek.SATURDAY -> "Sat"
    DayOfWeek.SUNDAY -> "Sun"
}

private fun monthName(month: Month): String = when (month) {
    Month.JANUARY -> "Jan"
    Month.FEBRUARY -> "Feb"
    Month.MARCH -> "Mar"
    Month.APRIL -> "Apr"
    Month.MAY -> "May"
    Month.JUNE -> "Jun"
    Month.JULY -> "Jul"
    Month.AUGUST -> "Aug"
    Month.SEPTEMBER -> "Sep"
    Month.OCTOBER -> "Oct"
    Month.NOVEMBER -> "Nov"
    Month.DECEMBER -> "Dec"
}

internal fun twoDigits(n: Int) = n.toString().padStart(2, '0')

/** How a player is shown: "You", their name, or Player X. */
internal fun playerName(userId: String?, me: String, members: Map<String, Member>): String = when (userId) {
    null -> PLAYER_X
    me -> "You"
    else -> members[userId]?.displayName ?: "A former member"
}

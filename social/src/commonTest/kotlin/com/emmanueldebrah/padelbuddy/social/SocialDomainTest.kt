package com.emmanueldebrah.padelbuddy.social

import com.emmanueldebrah.padelbuddy.core.GameFormat
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class ScoreTest {

    @Test
    fun theTeamWithMoreSetsWins() {
        assertEquals(Team.ONE, Score(listOf(6, 3, 10), listOf(4, 6, 8)).winner)
        assertEquals(Team.TWO, Score(listOf(2, 4), listOf(6, 6)).winner)
        assertNull(Score(listOf(6, 4), listOf(4, 6)).winner)
    }

    @Test
    fun parsesTypedScores() {
        assertEquals(Score(listOf(6, 3, 10), listOf(4, 6, 8)), Score.parse("6-4 3-6 10-8"))
        assertEquals(Score(listOf(6, 7), listOf(4, 5)), Score.parse(" 6-4, 7-5 "))
        assertNull(Score.parse("6-4 3"))
        assertNull(Score.parse("six-four"))
        assertNull(Score.parse(""))
        assertNull(Score.parse("6-4 6-4 6-4 6-4 6-4 6-4"))
    }

    @Test
    fun printsFromTeamOnesSide() {
        assertEquals("6-4 3-6 10-8", Score(listOf(6, 3, 10), listOf(4, 6, 8)).toString())
    }

    @Test
    fun rejectsScoresTheDatabaseWouldReject() {
        assertFailsWith<IllegalArgumentException> { Score(listOf(6, 6), listOf(4)) }
        assertFailsWith<IllegalArgumentException> { Score(emptyList(), emptyList()) }
        assertFailsWith<IllegalArgumentException> { Score(listOf(100), listOf(0)) }
    }
}

class ScoreStatusTest {
    private val a = Score(listOf(6, 6), listOf(4, 3))
    private val b = Score(listOf(6, 3, 10), listOf(4, 6, 8))

    private fun entry(id: String, by: String, score: Score, minute: Int) =
        ScoreEntry(id, by, score, Instant.fromEpochSeconds(0) + minute.minutes)

    @Test
    fun followsTheServerRule() {
        assertEquals(ScoreStatus.NONE, ScoreStatus.of(emptyList()))
        assertEquals(ScoreStatus.SINGLE, ScoreStatus.of(listOf(entry("1", "alice", a, 1))))
        assertEquals(ScoreStatus.AGREED, ScoreStatus.of(listOf(entry("1", "alice", a, 1), entry("2", "bob", a, 2))))
        assertEquals(ScoreStatus.DISPUTED, ScoreStatus.of(listOf(entry("1", "alice", a, 1), entry("2", "bob", b, 2))))
    }

    @Test
    fun onlyEachPersonsLatestScoreCounts() {
        val entries = listOf(
            entry("1", "alice", a, 1),
            entry("2", "bob", b, 2),
            entry("3", "alice", b, 3),
        )
        assertEquals(ScoreStatus.AGREED, ScoreStatus.of(entries))
    }
}

class RecordsTest {
    private var nextId = 0

    private fun match(team1: List<String?>, team2: List<String?>, score: Score?, disputedWith: Score? = null): Match {
        val format = if (team1.size == 1) GameFormat.SINGLES else GameFormat.DOUBLES
        val slots = team1.mapIndexed { i, id -> Slot(i + 1, Team.ONE, id) } +
            team2.mapIndexed { i, id -> Slot(team1.size + i + 1, Team.TWO, id) }
        val t0 = Instant.fromEpochSeconds(1_800_000_000)
        val entries = buildList {
            if (score != null) add(ScoreEntry("s${nextId++}", "rec", score, t0))
            if (disputedWith != null) add(ScoreEntry("s${nextId++}", "other", disputedWith, t0 + 1.minutes))
        }
        return Match("m${nextId++}", "g", null, "rec", format, t0, slots, entries)
    }

    private val team1Wins = Score(listOf(6, 6), listOf(3, 4))
    private val team2Wins = Score(listOf(3, 4), listOf(6, 6))

    private val matches = listOf(
        match(listOf("me", "bob"), listOf("cara", "dan"), team1Wins),
        match(listOf("me", "cara"), listOf("bob", "dan"), team2Wins),
        match(listOf("me", "bob"), listOf("cara", null), team1Wins),
        match(listOf("me"), listOf("dan"), team2Wins),
        match(listOf("me", "bob"), listOf("cara", "dan"), null),
        match(listOf("me", "bob"), listOf("cara", "dan"), team1Wins, disputedWith = team2Wins),
        match(listOf("bob", "cara"), listOf("dan", null), team1Wins),
    )

    @Test
    fun overallCountsOnlyConfirmedMatchesIPlayed() {
        assertEquals(Record(wins = 2, losses = 2), Records.overall("me", matches))
    }

    @Test
    fun headToHeadCountsOpponents() {
        val h2h = Records.headToHead("me", matches)
        assertEquals(Record(wins = 2, losses = 0), h2h["cara"])
        assertEquals(Record(wins = 1, losses = 2), h2h["dan"])
        assertEquals(Record(wins = 0, losses = 1), h2h["bob"])
        assertEquals(setOf("cara", "dan", "bob"), h2h.keys, "Player X has no record")
    }

    @Test
    fun partnerRecordsCountTeammatesOnly() {
        val partners = Records.partners("me", matches)
        assertEquals(Record(wins = 2, losses = 0), partners["bob"])
        assertEquals(Record(wins = 0, losses = 1), partners["cara"])
        assertNull(partners["dan"])
        assertNull(partners["me"])
    }
}

class ScheduleTest {
    // Tuesday 15 December 2026, 19:00 in London (GMT).
    private val firstSession = Instant.parse("2026-12-15T19:00:00Z")

    private fun session(recurrence: Recurrence?) =
        Session("s", "g", "Tuesday four", firstSession, 90, "Europe/London", recurrence)

    @Test
    fun aOneOffSessionIsShownUntilItEnds() {
        val oneOff = session(null)
        assertEquals(firstSession, oneOff.nextOccurrence(firstSession - 1.days))
        assertEquals(firstSession, oneOff.nextOccurrence(firstSession + 1.hours))
        assertNull(oneOff.nextOccurrence(firstSession + 2.hours))
    }

    @Test
    fun aWeeklySessionRollsOnToNextWeek() {
        val weekly = session(Recurrence.WEEKLY)
        assertEquals(Instant.parse("2026-12-22T19:00:00Z"), weekly.nextOccurrence(firstSession + 2.hours))
        assertEquals(Instant.parse("2026-12-22T19:00:00Z"), weekly.nextOccurrence(Instant.parse("2026-12-20T12:00:00Z")))
    }

    @Test
    fun aWeeklySessionKeepsItsLocalTimeAcrossTheClockChange() {
        val weekly = session(Recurrence.WEEKLY)
        // British Summer Time starts on 28 March 2027, so 19:00 local is 18:00 UTC.
        assertEquals(Instant.parse("2027-03-30T18:00:00Z"), weekly.nextOccurrence(Instant.parse("2027-03-29T09:00:00Z")))
    }

    @Test
    fun recurrenceRoundTripsThroughItsRule() {
        assertEquals(Recurrence.WEEKLY, Recurrence.fromRrule("FREQ=WEEKLY"))
        assertNull(Recurrence.fromRrule(null))
    }
}

class MatchDraftTest {
    @Test
    fun aDraftNeedsTheRightNumberOfPlayers() {
        assertFailsWith<IllegalArgumentException> {
            MatchDraft(null, null, GameFormat.DOUBLES, Instant.fromEpochSeconds(0), listOf("a"), listOf("b", null), null)
        }
    }

    @Test
    fun aPersonCanHoldOnlyOnePosition() {
        assertFailsWith<IllegalArgumentException> {
            MatchDraft(null, null, GameFormat.DOUBLES, Instant.fromEpochSeconds(0), listOf("a", "b"), listOf("a", null), null)
        }
    }

    @Test
    fun severalPlayerXAreAllowed() {
        MatchDraft("g", null, GameFormat.DOUBLES, Instant.fromEpochSeconds(0), listOf("a", null), listOf(null, null), null)
    }
}

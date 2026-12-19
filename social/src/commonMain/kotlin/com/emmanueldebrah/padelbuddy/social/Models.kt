package com.emmanueldebrah.padelbuddy.social

import com.emmanueldebrah.padelbuddy.core.GameFormat
import kotlin.time.Instant

data class Group(val id: String, val name: String, val myRole: GroupRole?)

enum class GroupRole { ADMIN, MEMBER }

data class Member(
    val userId: String,
    val displayName: String,
    val role: GroupRole,
    val shareStats: Boolean,
)

/** Only weekly repeats for now; stored as an RFC 5545 rule. */
enum class Recurrence(val rrule: String) {
    WEEKLY("FREQ=WEEKLY");

    companion object {
        fun fromRrule(rule: String?): Recurrence? = entries.firstOrNull { it.rrule == rule }
    }
}

data class Session(
    val id: String,
    val groupId: String,
    val title: String,
    val startsAt: Instant,
    val durationMinutes: Int,
    /** IANA name, so a weekly session keeps its local time across clock changes. */
    val timeZone: String,
    val recurrence: Recurrence?,
)

enum class Team(val number: Int) {
    ONE(1),
    TWO(2);

    val other: Team get() = if (this == ONE) TWO else ONE

    companion object {
        fun of(number: Int): Team = if (number == 1) ONE else TWO
    }
}

/** A player position. [userId] is null for "Player X" (ADR-012). */
data class Slot(val number: Int, val team: Team, val userId: String?)

data class ScoreEntry(
    val id: String,
    val submittedBy: String?,
    val score: Score,
    val createdAt: Instant,
)

data class Match(
    val id: String,
    val groupId: String?,
    val sessionId: String?,
    val recordedBy: String?,
    val format: GameFormat,
    val playedAt: Instant,
    val slots: List<Slot>,
    val scoreEntries: List<ScoreEntry>,
) {
    val scoreStatus: ScoreStatus get() = ScoreStatus.of(scoreEntries)

    fun team(team: Team): List<Slot> = slots.filter { it.team == team }.sortedBy { it.number }

    fun teamOf(userId: String): Team? = slots.firstOrNull { it.userId == userId }?.team

    /**
     * The score to show and count: the agreed score, or the only one submitted.
     * Null when nobody has submitted one or the submissions disagree.
     */
    val confirmedScore: Score?
        get() = when (scoreStatus) {
            ScoreStatus.AGREED, ScoreStatus.SINGLE -> scoreEntries.maxBy { it.createdAt }.score
            ScoreStatus.NONE, ScoreStatus.DISPUTED -> null
        }
}

/**
 * A match being logged. Each team lists one entry per position: a member's
 * user id, or null for "Player X".
 */
data class MatchDraft(
    val groupId: String?,
    val sessionId: String?,
    val format: GameFormat,
    val playedAt: Instant,
    val team1: List<String?>,
    val team2: List<String?>,
    val score: Score?,
) {
    init {
        require(team1.size == format.playersPerSide && team2.size == format.playersPerSide) {
            "a ${format.name.lowercase()} match needs ${format.playersPerSide} per side"
        }
        val named = (team1 + team2).filterNotNull()
        require(named.size == named.toSet().size) { "a player can only be in one position" }
        require(sessionId == null || groupId != null) { "a session belongs to a group" }
    }
}

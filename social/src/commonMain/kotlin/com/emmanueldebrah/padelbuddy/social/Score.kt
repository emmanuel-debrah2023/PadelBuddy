package com.emmanueldebrah.padelbuddy.social

/**
 * Games per set for each team, e.g. 6-4 3-6 10-8 is team1 = [6, 3, 10],
 * team2 = [4, 6, 8]. The same rules as the database check.
 */
data class Score(val team1: List<Int>, val team2: List<Int>) {
    init {
        require(team1.size in 1..5) { "a score has 1 to 5 sets" }
        require(team1.size == team2.size) { "both teams need a number for every set" }
        require((team1 + team2).all { it in 0..99 }) { "games must be between 0 and 99" }
    }

    /** The team that won more sets, or null if they won the same number. */
    val winner: Team?
        get() {
            val setsOne = team1.indices.count { team1[it] > team2[it] }
            val setsTwo = team1.indices.count { team2[it] > team1[it] }
            return when {
                setsOne > setsTwo -> Team.ONE
                setsTwo > setsOne -> Team.TWO
                else -> null
            }
        }

    /** "6-4 3-6 10-8" from team one's side. */
    override fun toString(): String = team1.indices.joinToString(" ") { "${team1[it]}-${team2[it]}" }

    companion object {
        /** Parses "6-4 3-6 10-8". Returns null if it isn't a valid score. */
        fun parse(text: String): Score? {
            val sets = text.trim().split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
            val pairs = sets.map { set ->
                val parts = set.split('-')
                if (parts.size != 2) return null
                val a = parts[0].toIntOrNull() ?: return null
                val b = parts[1].toIntOrNull() ?: return null
                a to b
            }
            return runCatching { Score(pairs.map { it.first }, pairs.map { it.second }) }.getOrNull()
        }
    }
}

/** Mirrors the server's rule (private.refresh_score_status) so the phone shows the same thing offline. */
enum class ScoreStatus {
    NONE,
    SINGLE,
    AGREED,
    DISPUTED;

    companion object {
        fun of(entries: List<ScoreEntry>): ScoreStatus {
            if (entries.isEmpty()) return NONE
            val latest = entries.groupBy { it.submittedBy }
                .values
                .map { perSubmitter -> perSubmitter.maxWith(compareBy({ it.createdAt }, { it.id })).score }
            return when {
                latest.toSet().size > 1 -> DISPUTED
                latest.size == 1 -> SINGLE
                else -> AGREED
            }
        }
    }
}

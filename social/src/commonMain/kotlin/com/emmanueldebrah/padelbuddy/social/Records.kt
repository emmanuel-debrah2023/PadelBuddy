package com.emmanueldebrah.padelbuddy.social

data class Record(val wins: Int = 0, val losses: Int = 0) {
    val played: Int get() = wins + losses

    operator fun plus(other: Record) = Record(wins + other.wins, losses + other.losses)
}

/**
 * Win/loss records for one player, from matches with a confirmed score
 * (agreed, or the only one submitted). Disputed and unscored matches don't count.
 */
object Records {

    fun overall(me: String, matches: List<Match>): Record =
        decided(me, matches).fold(Record()) { acc, (_, won) -> acc + result(won) }

    /** Per opponent: matches where they were on the other team. */
    fun headToHead(me: String, matches: List<Match>): Map<String, Record> =
        tally(me, matches) { match, myTeam -> match.team(myTeam.other).mapNotNull { it.userId } }

    /** Per partner: doubles matches where they were on my team. */
    fun partners(me: String, matches: List<Match>): Map<String, Record> =
        tally(me, matches) { match, myTeam -> match.team(myTeam).mapNotNull { it.userId }.filter { it != me } }

    private fun tally(
        me: String,
        matches: List<Match>,
        others: (Match, Team) -> List<String>,
    ): Map<String, Record> {
        val records = mutableMapOf<String, Record>()
        for ((match, won) in decided(me, matches)) {
            val myTeam = match.teamOf(me) ?: continue
            for (other in others(match, myTeam)) {
                records[other] = (records[other] ?: Record()) + result(won)
            }
        }
        return records
    }

    private fun decided(me: String, matches: List<Match>): List<Pair<Match, Boolean>> =
        matches.mapNotNull { match ->
            val myTeam = match.teamOf(me) ?: return@mapNotNull null
            val winner = match.confirmedScore?.winner ?: return@mapNotNull null
            match to (winner == myTeam)
        }

    private fun result(won: Boolean) = if (won) Record(wins = 1) else Record(losses = 1)
}

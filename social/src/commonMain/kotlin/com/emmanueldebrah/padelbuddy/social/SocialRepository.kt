package com.emmanueldebrah.padelbuddy.social

import kotlin.time.Instant
import kotlinx.coroutines.flow.Flow

/**
 * Groups, sessions and matches. Reads come from the phone's database and update
 * live; writes save locally first and upload in the background (ADR-010).
 * Functions returning [Result] need the network.
 */
interface SocialRepository {
    fun groups(): Flow<List<Group>>
    fun group(groupId: String): Flow<Group?>
    fun members(groupId: String): Flow<List<Member>>
    fun sessions(groupId: String): Flow<List<Session>>
    fun matches(groupId: String): Flow<List<Match>>

    /** Local changes not yet uploaded. */
    val pendingUploads: Flow<Long>

    suspend fun createGroup(name: String): String

    suspend fun scheduleSession(
        groupId: String,
        title: String,
        startsAt: Instant,
        durationMinutes: Int,
        timeZone: String,
        recurrence: Recurrence?,
    ): String

    suspend fun logMatch(draft: MatchDraft): String

    /** Submits a score for a match the user played in or recorded. */
    suspend fun submitScore(matchId: String, score: Score)

    suspend fun setShareStats(groupId: String, share: Boolean)

    /** A code anyone can use to join [groupId] for 7 days. */
    suspend fun createInvite(groupId: String): Result<String>

    /** Joins the group an invite code belongs to and returns its id. */
    suspend fun joinGroup(code: String): Result<String>

    /** Downloads changes from the server. */
    suspend fun refresh(): Result<Unit>
}

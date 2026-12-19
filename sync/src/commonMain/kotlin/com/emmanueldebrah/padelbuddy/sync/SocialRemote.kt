package com.emmanueldebrah.padelbuddy.sync

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import kotlin.time.Instant
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Reads the server's social data and calls its functions. Row-level security decides what comes back. */
interface SocialRemote {
    /** The user's groups, everyone in them, and the profiles the user may see. Small, so always fetched whole. */
    suspend fun membership(): Membership

    /** Sessions, matches, slots and scores changed after each table's cursor (all of them when it's null). */
    suspend fun changes(cursors: Map<String, String?>): Changes

    suspend fun createInvite(groupId: String): String

    suspend fun joinGroup(code: String): String
}

data class Membership(
    val groups: List<GroupDto>,
    val members: List<MemberDto>,
    val profiles: List<ProfileDto>,
)

data class Changes(
    val sessions: List<SessionDto>,
    val matches: List<MatchDto>,
    val slots: List<SlotDto>,
    val scores: List<ScoreDto>,
    /** New cursor per table, for tables that returned rows. */
    val cursors: Map<String, String>,
)

@Serializable
data class GroupDto(
    val id: String,
    val name: String,
    @SerialName("created_by") val createdBy: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
)

@Serializable
data class MemberDto(
    @SerialName("group_id") val groupId: String,
    @SerialName("user_id") val userId: String,
    val role: String,
    @SerialName("share_stats") val shareStats: Boolean,
)

@Serializable
data class ProfileDto(
    val id: String,
    @SerialName("display_name") val displayName: String,
)

@Serializable
data class SessionDto(
    val id: String,
    @SerialName("group_id") val groupId: String,
    val title: String,
    @SerialName("starts_at") val startsAt: String,
    @SerialName("duration_minutes") val durationMinutes: Int,
    @SerialName("time_zone") val timeZone: String,
    @SerialName("recurrence_rule") val recurrenceRule: String? = null,
    @SerialName("deleted_at") val deletedAt: String? = null,
    @SerialName("updated_at") val updatedAt: String,
)

@Serializable
data class MatchDto(
    val id: String,
    @SerialName("group_id") val groupId: String? = null,
    @SerialName("session_id") val sessionId: String? = null,
    @SerialName("recorded_by") val recordedBy: String? = null,
    val format: String,
    @SerialName("played_at") val playedAt: String,
    @SerialName("deleted_at") val deletedAt: String? = null,
    @SerialName("updated_at") val updatedAt: String,
)

@Serializable
data class SlotDto(
    @SerialName("match_id") val matchId: String,
    @SerialName("slot_number") val slotNumber: Int,
    val team: Int,
    @SerialName("user_id") val userId: String? = null,
    @SerialName("updated_at") val updatedAt: String,
)

@Serializable
data class ScoreDto(
    val id: String,
    @SerialName("match_id") val matchId: String,
    @SerialName("submitted_by") val submittedBy: String? = null,
    @SerialName("team1_games") val team1Games: List<Int>,
    @SerialName("team2_games") val team2Games: List<Int>,
    @SerialName("created_at") val createdAt: String,
)

/** Postgres timestamps ("…+00:00") as UTC instants ("…Z"), which sort and compare as text. */
internal fun normaliseTimestamp(value: String): String = Instant.parse(value).toString()

class SupabaseSocialRemote(private val client: SupabaseClient) : SocialRemote {

    override suspend fun membership() = Membership(
        groups = client.from("groups").select().decodeList<GroupDto>(),
        members = client.from("group_members").select().decodeList<MemberDto>(),
        profiles = client.from("profiles").select().decodeList<ProfileDto>(),
    )

    override suspend fun changes(cursors: Map<String, String?>): Changes {
        val sessions = since<SessionDto>(SESSIONS, "updated_at", cursors[SESSIONS]) { it.updatedAt }
        val matches = since<MatchDto>(MATCHES, "updated_at", cursors[MATCHES]) { it.updatedAt }
        val slots = since<SlotDto>(SLOTS, "updated_at", cursors[SLOTS]) { it.updatedAt }
        val scores = since<ScoreDto>(SCORES, "created_at", cursors[SCORES]) { it.createdAt }
        return Changes(
            sessions = sessions,
            matches = matches,
            slots = slots,
            scores = scores,
            cursors = buildMap {
                sessions.lastOrNull()?.let { put(SESSIONS, normaliseTimestamp(it.updatedAt)) }
                matches.lastOrNull()?.let { put(MATCHES, normaliseTimestamp(it.updatedAt)) }
                slots.lastOrNull()?.let { put(SLOTS, normaliseTimestamp(it.updatedAt)) }
                scores.lastOrNull()?.let { put(SCORES, normaliseTimestamp(it.createdAt)) }
            },
        )
    }

    override suspend fun createInvite(groupId: String): String =
        client.postgrest.rpc("create_group_invite", buildJsonObject { put("p_group_id", groupId) }).decodeAs<String>()

    override suspend fun joinGroup(code: String): String =
        client.postgrest.rpc("join_group", buildJsonObject { put("p_code", code) }).decodeAs<String>()

    /**
     * Rows changed after [cursor], oldest first, in pages. Rows sharing the exact
     * timestamp at a page edge could be skipped; at 1,000 rows a page that needs
     * a thousand edits in the same microsecond, so it is accepted for now.
     */
    private suspend inline fun <reified T : Any> since(
        table: String,
        column: String,
        cursor: String?,
        crossinline stampOf: (T) -> String,
    ): List<T> {
        val rows = mutableListOf<T>()
        var after = cursor
        while (true) {
            val from = after
            val page = client.from(table).select {
                if (from != null) filter { gt(column, from) }
                order(column, Order.ASCENDING)
                limit(PAGE_SIZE)
            }.decodeList<T>()
            rows += page
            if (page.size < PAGE_SIZE) return rows
            after = normaliseTimestamp(stampOf(page.last()))
        }
    }

    companion object {
        const val SESSIONS = "sessions"
        const val MATCHES = "matches"
        const val SLOTS = "match_slots"
        const val SCORES = "score_entries"
        val INCREMENTAL_TABLES = listOf(SESSIONS, MATCHES, SLOTS, SCORES)
        private const val PAGE_SIZE = 1000L
    }
}

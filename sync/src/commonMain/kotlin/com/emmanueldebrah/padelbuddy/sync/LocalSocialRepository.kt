package com.emmanueldebrah.padelbuddy.sync

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOneOrNull
import com.emmanueldebrah.padelbuddy.core.GameFormat
import com.emmanueldebrah.padelbuddy.social.Group
import com.emmanueldebrah.padelbuddy.social.GroupRole
import com.emmanueldebrah.padelbuddy.social.Match
import com.emmanueldebrah.padelbuddy.social.MatchDraft
import com.emmanueldebrah.padelbuddy.social.Member
import com.emmanueldebrah.padelbuddy.social.Recurrence
import com.emmanueldebrah.padelbuddy.social.Score
import com.emmanueldebrah.padelbuddy.social.ScoreEntry
import com.emmanueldebrah.padelbuddy.social.Session
import com.emmanueldebrah.padelbuddy.social.Slot
import com.emmanueldebrah.padelbuddy.social.SocialRepository
import com.emmanueldebrah.padelbuddy.social.Team
import com.emmanueldebrah.padelbuddy.sync.SupabaseSocialRemote.Companion.INCREMENTAL_TABLES
import com.emmanueldebrah.padelbuddy.sync.db.PadelDatabase
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.postgrest.exception.PostgrestRestException
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Instant
import kotlin.uuid.Uuid
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.IOException
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/**
 * [SocialRepository] backed by the phone's database (ADR-010). Every write
 * saves the local row and its outbox entry in one transaction, then wakes the
 * sync engine. [refresh] uploads first and only then replaces the local copy
 * with the server's, so it never overwrites a change still waiting to upload.
 */
class LocalSocialRepository(
    private val database: PadelDatabase,
    private val outbox: OutboxStore,
    private val engine: SyncEngine,
    private val remote: SocialRemote,
    private val userId: StateFlow<String?>,
    private val ioContext: CoroutineContext,
    private val clock: () -> Instant = { Clock.System.now() },
    private val newId: () -> String = { Uuid.random().toString() },
) : SocialRepository {

    private val q = database.socialQueries
    private val writeLock = Mutex()

    // ---------------------------------------------------------------- reads

    override fun groups(): Flow<List<Group>> = userId.flatMapLatest { me ->
        if (me == null) {
            flowOf(emptyList())
        } else {
            q.myGroups(me).asFlow().mapToList(ioContext).map { rows ->
                rows.map { Group(it.id, it.name, roleOf(it.role)) }
            }
        }
    }

    override fun group(groupId: String): Flow<Group?> = userId.flatMapLatest { me ->
        q.myGroup(me ?: "", groupId).asFlow().mapToOneOrNull(ioContext).map { row ->
            row?.let { Group(it.id, it.name, it.role?.let(::roleOf)) }
        }
    }

    override fun members(groupId: String): Flow<List<Member>> =
        q.members(groupId).asFlow().mapToList(ioContext).map { rows ->
            rows.map { Member(it.user_id, it.display_name, roleOf(it.role), it.share_stats != 0L) }
        }

    override fun sessions(groupId: String): Flow<List<Session>> =
        q.sessions(groupId).asFlow().mapToList(ioContext).map { rows ->
            rows.map {
                Session(
                    id = it.id,
                    groupId = it.group_id,
                    title = it.title,
                    startsAt = Instant.fromEpochMilliseconds(it.starts_at),
                    durationMinutes = it.duration_minutes.toInt(),
                    timeZone = it.time_zone,
                    recurrence = Recurrence.fromRrule(it.recurrence_rule),
                )
            }
        }

    override fun matches(groupId: String): Flow<List<Match>> = combine(
        q.matches(groupId).asFlow().mapToList(ioContext),
        q.slotsForGroup(groupId).asFlow().mapToList(ioContext),
        q.scoresForGroup(groupId).asFlow().mapToList(ioContext),
    ) { matches, slots, scores ->
        val slotsByMatch = slots.groupBy { it.match_id }
        val scoresByMatch = scores.groupBy { it.match_id }
        matches.map { m ->
            Match(
                id = m.id,
                groupId = m.group_id,
                sessionId = m.session_id,
                recordedBy = m.recorded_by,
                format = formatOf(m.format),
                playedAt = Instant.fromEpochMilliseconds(m.played_at),
                slots = slotsByMatch[m.id].orEmpty()
                    .map { Slot(it.slot_number.toInt(), Team.of(it.team.toInt()), it.user_id) }
                    .sortedBy { it.number },
                scoreEntries = scoresByMatch[m.id].orEmpty().map {
                    ScoreEntry(
                        id = it.id,
                        submittedBy = it.submitted_by,
                        score = Score(games(it.team1_games), games(it.team2_games)),
                        createdAt = Instant.fromEpochMilliseconds(it.created_at),
                    )
                },
            )
        }
    }

    override val pendingUploads: Flow<Long> get() = engine.pendingCount

    // ---------------------------------------------------------------- writes

    override suspend fun createGroup(name: String): String {
        val me = requireUser()
        val id = newId()
        val trimmed = name.trim()
        require(trimmed.length in 1..80) { "A group name needs 1 to 80 characters." }
        write {
            q.upsertGroup(id, trimmed, me, 0)
            // The server's trigger makes the creator an admin; mirror it locally.
            q.upsertMember(id, me, ROLE_ADMIN, 0)
            enqueue(InsertRow("groups", buildJsonObject {
                put("id", id)
                put("name", trimmed)
                put("created_by", me)
            }))
        }
        return id
    }

    override suspend fun scheduleSession(
        groupId: String,
        title: String,
        startsAt: Instant,
        durationMinutes: Int,
        timeZone: String,
        recurrence: Recurrence?,
    ): String {
        val me = requireUser()
        val id = newId()
        val trimmed = title.trim()
        require(trimmed.length in 1..80) { "A session title needs 1 to 80 characters." }
        require(durationMinutes in 15..480) { "A session lasts 15 minutes to 8 hours." }
        write {
            q.upsertSession(
                id, groupId, trimmed, startsAt.toEpochMilliseconds(), durationMinutes.toLong(),
                timeZone, recurrence?.rrule, 0,
            )
            enqueue(InsertRow("sessions", buildJsonObject {
                put("id", id)
                put("group_id", groupId)
                put("title", trimmed)
                put("starts_at", startsAt.toString())
                put("duration_minutes", durationMinutes)
                put("time_zone", timeZone)
                put("recurrence_rule", recurrence?.rrule)
                put("created_by", me)
            }))
        }
        return id
    }

    override suspend fun logMatch(draft: MatchDraft): String {
        val me = requireUser()
        val matchId = newId()
        val positions = draft.team1.map { Team.ONE to it } + draft.team2.map { Team.TWO to it }
        write {
            q.upsertMatch(
                matchId, draft.groupId, draft.sessionId, me, formatName(draft.format),
                draft.playedAt.toEpochMilliseconds(), 0,
            )
            enqueue(InsertRow("matches", buildJsonObject {
                put("id", matchId)
                put("group_id", draft.groupId)
                put("session_id", draft.sessionId)
                put("recorded_by", me)
                put("format", formatName(draft.format))
                put("played_at", draft.playedAt.toString())
            }))
            positions.forEachIndexed { index, (team, player) ->
                val slot = index + 1
                q.upsertSlot(matchId, slot.toLong(), team.number.toLong(), player)
                enqueue(InsertRow("match_slots", buildJsonObject {
                    put("match_id", matchId)
                    put("slot_number", slot)
                    put("team", team.number)
                    put("user_id", player)
                }))
            }
            draft.score?.let { insertScore(matchId, me, it) }
        }
        return matchId
    }

    override suspend fun submitScore(matchId: String, score: Score) {
        val me = requireUser()
        write { insertScore(matchId, me, score) }
    }

    override suspend fun setShareStats(groupId: String, share: Boolean) {
        val me = requireUser()
        write {
            q.setShareStats(share = if (share) 1 else 0, groupId = groupId, userId = me)
            enqueue(UpdateRow(
                table = "group_members",
                key = buildJsonObject {
                    put("group_id", groupId)
                    put("user_id", me)
                },
                changes = buildJsonObject { put("share_stats", share) },
            ))
        }
    }

    // ---------------------------------------------------------------- online

    override suspend fun createInvite(groupId: String): Result<String> = online {
        requireUser()
        engine.syncNow() // the group may have been created offline
        remote.createInvite(groupId)
    }

    override suspend fun joinGroup(code: String): Result<String> = online {
        requireUser()
        val groupId = remote.joinGroup(code.trim())
        refresh()
        groupId
    }

    override suspend fun refresh(): Result<Unit> = online {
        requireUser()
        engine.syncNow()
        if (outbox.pendingCountNow() > 0) return@online // upload first; keep the local copy until then

        val membership = remote.membership()
        val knownGroups = withContext(ioContext) { q.myGroups(userId.value ?: "").executeAsList().map { it.id }.toSet() }
        val joinedNewGroup = membership.groups.any { it.id !in knownGroups }
        val cursors = if (joinedNewGroup) {
            // A new group's history is older than our cursors: fetch everything once.
            INCREMENTAL_TABLES.associateWith { null }
        } else {
            withContext(ioContext) { INCREMENTAL_TABLES.associateWith { q.cursorFor(it).executeAsOneOrNull() } }
        }
        val changes = remote.changes(cursors)

        writeLock.withLock {
            if (outbox.pendingCountNow() > 0) return@withLock
            withContext(ioContext) { database.transaction { apply(membership, changes) } }
        }
    }

    /** Wipes everything local, e.g. when the user signs out. */
    suspend fun clearLocalData() = writeLock.withLock {
        outbox.clear()
        withContext(ioContext) {
            database.transaction {
                q.clearGroups()
                q.clearMembers()
                q.clearProfiles()
                q.clearSessions()
                q.clearMatches()
                q.clearSlots()
                q.clearScores()
                q.clearCursors()
            }
        }
    }

    // ---------------------------------------------------------------- helpers

    private fun apply(membership: Membership, changes: Changes) {
        q.clearGroups()
        q.clearMembers()
        q.clearProfiles()
        membership.groups.forEach { q.upsertGroup(it.id, it.name, it.createdBy, if (it.deletedAt != null) 1 else 0) }
        membership.members.forEach { q.upsertMember(it.groupId, it.userId, it.role, if (it.shareStats) 1 else 0) }
        membership.profiles.forEach { q.upsertProfile(it.id, it.displayName) }

        changes.sessions.forEach {
            q.upsertSession(
                it.id, it.groupId, it.title, millis(it.startsAt), it.durationMinutes.toLong(),
                it.timeZone, it.recurrenceRule, if (it.deletedAt != null) 1 else 0,
            )
        }
        changes.matches.forEach {
            q.upsertMatch(
                it.id, it.groupId, it.sessionId, it.recordedBy, it.format, millis(it.playedAt),
                if (it.deletedAt != null) 1 else 0,
            )
        }
        changes.slots.forEach { q.upsertSlot(it.matchId, it.slotNumber.toLong(), it.team.toLong(), it.userId) }
        changes.scores.forEach {
            q.upsertScore(it.id, it.matchId, it.submittedBy, encodeGames(it.team1Games), encodeGames(it.team2Games), millis(it.createdAt))
        }
        changes.cursors.forEach { (table, cursor) -> q.setCursor(table, cursor) }
    }

    private fun insertScore(matchId: String, me: String, score: Score) {
        val id = newId()
        q.upsertScore(id, matchId, me, encodeGames(score.team1), encodeGames(score.team2), clock().toEpochMilliseconds())
        enqueue(InsertRow("score_entries", buildJsonObject {
            put("id", id)
            put("match_id", matchId)
            put("submitted_by", me)
            putJsonArray("team1_games") { score.team1.forEach { add(it) } }
            putJsonArray("team2_games") { score.team2.forEach { add(it) } }
        }))
    }

    /** Must run inside [write]'s transaction. */
    private fun enqueue(write: OutboxWrite) {
        outbox.enqueueInTransaction(newId(), write, clock().toEpochMilliseconds())
    }

    private suspend fun write(block: () -> Unit) {
        writeLock.withLock {
            withContext(ioContext) { database.transaction { block() } }
        }
        engine.requestSync()
    }

    private fun requireUser(): String = userId.value ?: throw IllegalStateException("Sign in first.")

    /** Runs a network call, turning failures into readable messages. */
    private suspend fun <T> online(block: suspend () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: IOException) {
        Result.failure(IllegalStateException("You're offline. Your changes are saved and will sync later."))
    } catch (e: PostgrestRestException) {
        Result.failure(IllegalStateException(if (e.code == "P0002" || e.code == "42501") e.error else "The server couldn't do that. Try again."))
    } catch (e: RestException) {
        Result.failure(IllegalStateException(if (e.statusCode == 401) "Sign in again to continue." else "The server couldn't do that. Try again."))
    } catch (e: IllegalStateException) {
        Result.failure(e)
    }

    private companion object {
        const val ROLE_ADMIN = "admin"

        fun roleOf(role: String) = if (role == ROLE_ADMIN) GroupRole.ADMIN else GroupRole.MEMBER

        fun formatOf(format: String) = if (format == "singles") GameFormat.SINGLES else GameFormat.DOUBLES

        fun formatName(format: GameFormat) = format.name.lowercase()

        fun games(text: String): List<Int> = text.split(',').map { it.trim().toInt() }

        fun encodeGames(games: List<Int>) = games.joinToString(",")

        fun millis(timestamp: String) = Instant.parse(timestamp).toEpochMilliseconds()
    }
}


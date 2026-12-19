package com.emmanueldebrah.padelbuddy.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.emmanueldebrah.padelbuddy.core.GameFormat
import com.emmanueldebrah.padelbuddy.social.GroupRole
import com.emmanueldebrah.padelbuddy.social.MatchDraft
import com.emmanueldebrah.padelbuddy.social.Recurrence
import com.emmanueldebrah.padelbuddy.social.Score
import com.emmanueldebrah.padelbuddy.social.ScoreStatus
import com.emmanueldebrah.padelbuddy.social.Team
import com.emmanueldebrah.padelbuddy.sync.db.PadelDatabase
import java.util.Properties
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

class LocalSocialRepositoryTest {

    private val now = Instant.parse("2026-12-15T21:00:00Z")

    private class Fixture(
        val repo: LocalSocialRepository,
        val uploads: RecordingUploader,
        val remote: FakeRemote,
        val engine: SyncEngine,
    )

    private fun TestScope.fixture(): Fixture {
        val database = PadelDatabase(JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), PadelDatabase.Schema))
        val outbox = OutboxStore(database, EmptyCoroutineContext)
        val uploads = RecordingUploader()
        val engine = SyncEngine(outbox, uploads, clock = { testScheduler.currentTime })
        val remote = FakeRemote()
        var n = 0
        val repo = LocalSocialRepository(
            database = database,
            outbox = outbox,
            engine = engine,
            remote = remote,
            userId = MutableStateFlow("me"),
            ioContext = EmptyCoroutineContext,
            clock = { now },
            newId = { "id-${++n}" },
        )
        return Fixture(repo, uploads, remote, engine)
    }

    @Test
    fun creatingAGroupShowsItAtOnceAndQueuesTheUpload() = runTest {
        val f = fixture()
        val id = f.repo.createGroup("  Tuesday four ")

        val groups = f.repo.groups().first()
        assertEquals(listOf("Tuesday four"), groups.map { it.name })
        assertEquals(GroupRole.ADMIN, groups.single().myRole)
        assertEquals(1L, f.repo.pendingUploads.first())

        f.engine.syncNow()
        val insert = f.uploads.writes.single() as InsertRow
        assertEquals("groups", insert.table)
        assertEquals(id, insert.row["id"]?.jsonPrimitive?.content)
        assertEquals("me", insert.row["created_by"]?.jsonPrimitive?.content)
    }

    @Test
    fun aLoggedMatchAppearsWithItsPlayersAndScoreAndUploadsInOrder() = runTest {
        val f = fixture()
        val groupId = f.repo.createGroup("Tuesday four")
        val score = Score(listOf(6, 3, 10), listOf(4, 6, 8))
        f.repo.logMatch(
            MatchDraft(groupId, null, GameFormat.DOUBLES, now, listOf("me", "bob"), listOf("cara", null), score),
        )

        val match = f.repo.matches(groupId).first().single()
        assertEquals(listOf("me", "bob"), match.team(Team.ONE).map { it.userId })
        assertEquals(listOf("cara", null), match.team(Team.TWO).map { it.userId })
        assertEquals(score, match.confirmedScore)
        assertEquals(ScoreStatus.SINGLE, match.scoreStatus)

        f.engine.syncNow()
        assertEquals(
            listOf("groups", "matches", "match_slots", "match_slots", "match_slots", "match_slots", "score_entries"),
            f.uploads.writes.map { it.table },
        )
        val playerX = f.uploads.writes.filterIsInstance<InsertRow>().last { it.table == "match_slots" }
        assertEquals(JsonPrimitive(null as String?), playerX.row["user_id"])
    }

    @Test
    fun myLatestScoreReplacesMyEarlierOne() = runTest {
        val f = fixture()
        val groupId = f.repo.createGroup("Tuesday four")
        val score = Score(listOf(6, 6), listOf(3, 4))
        val matchId = f.repo.logMatch(
            MatchDraft(groupId, null, GameFormat.SINGLES, now, listOf("me"), listOf("bob"), score),
        )
        f.repo.submitScore(matchId, Score(listOf(6, 6), listOf(3, 5)))
        assertEquals(ScoreStatus.SINGLE, f.repo.matches(groupId).first().single().scoreStatus, "the same person's latest counts")
    }

    @Test
    fun sessionsKeepTheirRecurrence() = runTest {
        val f = fixture()
        val groupId = f.repo.createGroup("Tuesday four")
        f.repo.scheduleSession(groupId, "Tuesday night", now, 90, "Europe/London", Recurrence.WEEKLY)

        val session = f.repo.sessions(groupId).first().single()
        assertEquals(Recurrence.WEEKLY, session.recurrence)
        assertEquals(now, session.startsAt)
    }

    @Test
    fun refreshReplacesMembershipAndSavesCursors() = runTest {
        val f = fixture()
        f.remote.membership = Membership(
            groups = listOf(GroupDto("g1", "Tuesday four", "bob")),
            members = listOf(MemberDto("g1", "me", "member", false), MemberDto("g1", "bob", "admin", true)),
            profiles = listOf(ProfileDto("me", "Me"), ProfileDto("bob", "Bob")),
        )
        f.remote.changes = Changes(
            sessions = emptyList(),
            matches = listOf(MatchDto("m1", "g1", null, "bob", "singles", "2026-12-15T19:30:00+00:00", null, "2026-12-15T20:00:00.123456+00:00")),
            slots = listOf(SlotDto("m1", 1, 1, "bob", "2026-12-15T20:00:00+00:00"), SlotDto("m1", 2, 2, "me", "2026-12-15T20:00:00+00:00")),
            scores = listOf(ScoreDto("s1", "m1", "bob", listOf(6, 6), listOf(1, 2), "2026-12-15T20:01:00+00:00")),
            cursors = mapOf("matches" to "2026-12-15T20:00:00.123456Z"),
        )

        assertTrue(f.repo.refresh().isSuccess)

        assertEquals(listOf("Tuesday four"), f.repo.groups().first().map { it.name })
        assertEquals(listOf("Bob", "Me"), f.repo.members("g1").first().map { it.displayName })
        val match = f.repo.matches("g1").first().single()
        assertEquals(Team.ONE, match.confirmedScore?.winner)
        assertEquals(mapOf("sessions" to null, "matches" to null, "match_slots" to null, "score_entries" to null), f.remote.lastCursors, "a new group fetches everything")

        f.repo.refresh()
        assertEquals("2026-12-15T20:00:00.123456Z", f.remote.lastCursors["matches"], "the next refresh starts from the saved cursor")
    }

    @Test
    fun refreshNeverOverwritesChangesStillWaitingToUpload() = runTest {
        val f = fixture()
        f.uploads.online = false
        f.repo.createGroup("Made offline")
        f.remote.membership = Membership(emptyList(), emptyList(), emptyList())

        assertTrue(f.repo.refresh().isSuccess)

        assertEquals(listOf("Made offline"), f.repo.groups().first().map { it.name })
        assertEquals(0, f.remote.membershipCalls, "nothing is downloaded until uploads finish")
    }

    @Test
    fun sharingStatsQueuesAnUpdateForMyMembership() = runTest {
        val f = fixture()
        val groupId = f.repo.createGroup("Tuesday four")
        f.repo.setShareStats(groupId, true)

        assertTrue(f.repo.members(groupId).first().single().shareStats)
        f.engine.syncNow()
        val update = f.uploads.writes.filterIsInstance<UpdateRow>().single()
        assertEquals("group_members", update.table)
        assertEquals("me", update.key["user_id"]?.jsonPrimitive?.content)
    }

    @Test
    fun signingOutClearsEverything() = runTest {
        val f = fixture()
        f.uploads.online = false
        f.repo.createGroup("Tuesday four")
        f.repo.clearLocalData()

        assertTrue(f.repo.groups().first().isEmpty())
        assertEquals(0L, f.repo.pendingUploads.first())
    }

    @Test
    fun joiningAGroupNeedsTheNetwork() = runTest {
        val f = fixture()
        f.remote.offline = true
        val result = f.repo.joinGroup("ABCD-EFGH")
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("offline"))
    }
}

private class RecordingUploader : Uploader {
    val writes = mutableListOf<OutboxWrite>()
    var online = true

    override suspend fun upload(write: OutboxWrite): UploadResult {
        if (!online) return UploadResult.RetryLater("offline")
        writes += write
        return UploadResult.Applied
    }
}

private class FakeRemote : SocialRemote {
    var membership = Membership(emptyList(), emptyList(), emptyList())
    var changes = Changes(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
    var lastCursors: Map<String, String?> = emptyMap()
    var membershipCalls = 0
    var offline = false

    override suspend fun membership(): Membership {
        if (offline) throw kotlinx.io.IOException("offline")
        membershipCalls++
        return membership
    }

    override suspend fun changes(cursors: Map<String, String?>): Changes {
        lastCursors = cursors
        val result = changes
        changes = Changes(emptyList(), emptyList(), emptyList(), emptyList(), emptyMap())
        return result
    }

    override suspend fun createInvite(groupId: String) = "ABCD-EFGH"

    override suspend fun joinGroup(code: String): String {
        if (offline) throw kotlinx.io.IOException("offline")
        return "g1"
    }
}

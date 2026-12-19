package com.emmanueldebrah.padelbuddy.feature.social

import com.emmanueldebrah.padelbuddy.core.GameFormat
import com.emmanueldebrah.padelbuddy.social.Group
import com.emmanueldebrah.padelbuddy.social.GroupRole
import com.emmanueldebrah.padelbuddy.social.Match
import com.emmanueldebrah.padelbuddy.social.MatchDraft
import com.emmanueldebrah.padelbuddy.social.Member
import com.emmanueldebrah.padelbuddy.social.Recurrence
import com.emmanueldebrah.padelbuddy.social.Score
import com.emmanueldebrah.padelbuddy.social.ScoreEntry
import com.emmanueldebrah.padelbuddy.social.ScoreStatus
import com.emmanueldebrah.padelbuddy.social.Session
import com.emmanueldebrah.padelbuddy.social.Slot
import com.emmanueldebrah.padelbuddy.social.SocialRepository
import com.emmanueldebrah.padelbuddy.social.Team
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.datetime.TimeZone

private val NOW = Instant.parse("2026-12-15T19:45:00Z") // Tuesday, during the session

class SocialViewModelsTest {

    @BeforeTest
    fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @AfterTest
    fun tearDown() = Dispatchers.resetMain()

    private val members = listOf(
        Member("me", "Me", GroupRole.ADMIN, false),
        Member("bob", "Bob", GroupRole.MEMBER, false),
        Member("cara", "Cara", GroupRole.MEMBER, false),
    )
    private val session = Session("s1", "g", "Tuesday night", Instant.parse("2026-12-15T19:00:00Z"), 90, "Europe/London", Recurrence.WEEKLY)

    @Test
    fun logMatchStartsWithMeOnTeamOneAndOffersTheCurrentSession() = runTest {
        val repo = FakeRepo(members = members, sessions = listOf(session))
        val vm = LogMatchViewModel(repo, "g", "me", clock = { NOW })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }

        assertEquals(listOf("me", null), vm.state.value.form.team1)
        assertEquals(listOf(null, null), vm.state.value.form.team2)
        assertEquals("s1", vm.state.value.currentSession?.id)
    }

    @Test
    fun pickingSomeoneAlreadyPlacedMovesThem() = runTest {
        val vm = LogMatchViewModel(FakeRepo(members = members), "g", "me", clock = { NOW })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }

        vm.setPlayer(team = 2, position = 0, userId = "me")
        assertEquals(listOf(null, null), vm.state.value.form.team1)
        assertEquals(listOf("me", null), vm.state.value.form.team2)
    }

    @Test
    fun savingLogsTheMatchWithItsScoreAndSession() = runTest {
        val repo = FakeRepo(members = members, sessions = listOf(session))
        val vm = LogMatchViewModel(repo, "g", "me", clock = { NOW })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }

        vm.setPlayer(1, 1, "bob")
        vm.setPlayer(2, 0, "cara")
        vm.setScoreText("6-4 6-3")
        vm.save()

        val draft = repo.logged.single()
        assertEquals(listOf("me", "bob"), draft.team1)
        assertEquals(listOf("cara", null), draft.team2)
        assertEquals(Score(listOf(6, 6), listOf(4, 3)), draft.score)
        assertEquals("s1", draft.sessionId)
        assertTrue(vm.state.value.form.saved)
    }

    @Test
    fun aMistypedScoreIsCaughtBeforeSaving() = runTest {
        val repo = FakeRepo(members = members)
        val vm = LogMatchViewModel(repo, "g", "me", clock = { NOW })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }

        vm.setScoreText("6 4")
        vm.save()
        assertTrue(repo.logged.isEmpty())
        assertNotNull(vm.state.value.form.error)
    }

    @Test
    fun switchingToSinglesResetsTheTeams() = runTest {
        val vm = LogMatchViewModel(FakeRepo(members = members), "g", "me", clock = { NOW })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }

        vm.setFormat(GameFormat.SINGLES)
        assertEquals(listOf("me"), vm.state.value.form.team1)
        assertEquals(listOf(null), vm.state.value.form.team2)
    }

    @Test
    fun groupShowsRecordsMatchesAndWhatICanConfirm() = runTest {
        val match = Match(
            id = "m1", groupId = "g", sessionId = null, recordedBy = "bob", format = GameFormat.DOUBLES,
            playedAt = NOW - 1.hours,
            slots = listOf(Slot(1, Team.ONE, "me"), Slot(2, Team.ONE, "bob"), Slot(3, Team.TWO, "cara"), Slot(4, Team.TWO, null)),
            scoreEntries = listOf(ScoreEntry("e1", "bob", Score(listOf(6, 6), listOf(4, 3)), NOW - 1.hours)),
        )
        val repo = FakeRepo(members = members, sessions = listOf(session), matches = listOf(match))
        val vm = GroupViewModel(repo, "g", "me", zone = TimeZone.of("Europe/London"), clock = { NOW })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }

        val state = vm.state.value
        assertEquals("Tuesday four", state.name)
        assertEquals("Tuesday night: Tue 15 Dec, 19:00", state.nextSession)
        val row = state.matches.single()
        assertEquals("You & Bob", row.team1)
        assertEquals("Cara & Player X", row.team2)
        assertEquals(ScoreStatus.SINGLE, row.status)
        assertEquals(true, row.iWon)
        assertEquals(Score(listOf(6, 6), listOf(4, 3)), row.scoreToConfirm, "Bob's score is mine to confirm")
        assertEquals(1, state.overall.wins)
        assertEquals(listOf("Cara"), state.headToHead.map { it.name })
        assertEquals(listOf("Bob"), state.partners.map { it.name })
    }

    @Test
    fun iCannotConfirmMyOwnScore() = runTest {
        val match = Match(
            "m1", "g", null, "me", GameFormat.SINGLES, NOW,
            listOf(Slot(1, Team.ONE, "me"), Slot(2, Team.TWO, "bob")),
            listOf(ScoreEntry("e1", "me", Score(listOf(6), listOf(2)), NOW)),
        )
        val vm = GroupViewModel(FakeRepo(members = members, matches = listOf(match)), "g", "me", clock = { NOW })
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { vm.state.collect {} }
        assertNull(vm.state.value.matches.single().scoreToConfirm)
    }

    @Test
    fun scheduleRefusesTimesInThePast() = runTest {
        val repo = FakeRepo()
        val vm = ScheduleSessionViewModel(repo, "g", zone = TimeZone.of("Europe/London"), clock = { NOW })
        vm.shiftTime(-4) // 18:00 today, already gone
        vm.save()
        assertEquals("Pick a time in the future.", vm.state.value.error)

        vm.setDay(1)
        vm.save()
        assertTrue(vm.state.value.saved)
        assertEquals(Instant.parse("2026-12-16T18:00:00Z"), repo.scheduled.single())
    }
}

private class FakeRepo(
    members: List<Member> = emptyList(),
    sessions: List<Session> = emptyList(),
    matches: List<Match> = emptyList(),
) : SocialRepository {
    private val membersFlow = MutableStateFlow(members)
    private val sessionsFlow = MutableStateFlow(sessions)
    private val matchesFlow = MutableStateFlow(matches)
    val logged = mutableListOf<MatchDraft>()
    val scheduled = mutableListOf<Instant>()

    override fun groups(): Flow<List<Group>> = MutableStateFlow(listOf(Group("g", "Tuesday four", GroupRole.ADMIN)))
    override fun group(groupId: String): Flow<Group?> = groups().map { it.firstOrNull() }
    override fun members(groupId: String): Flow<List<Member>> = membersFlow
    override fun sessions(groupId: String): Flow<List<Session>> = sessionsFlow
    override fun matches(groupId: String): Flow<List<Match>> = matchesFlow
    override val pendingUploads: Flow<Long> = MutableStateFlow(0L)
    override suspend fun createGroup(name: String) = "g2"
    override suspend fun scheduleSession(
        groupId: String, title: String, startsAt: Instant, durationMinutes: Int, timeZone: String, recurrence: Recurrence?,
    ): String {
        scheduled += startsAt
        return "s2"
    }
    override suspend fun logMatch(draft: MatchDraft): String {
        logged += draft
        return "m2"
    }
    override suspend fun submitScore(matchId: String, score: Score) {}
    override suspend fun setShareStats(groupId: String, share: Boolean) {}
    override suspend fun createInvite(groupId: String) = Result.success("ABCD-EFGH")
    override suspend fun joinGroup(code: String) = Result.success("g")
    override suspend fun refresh() = Result.success(Unit)
}

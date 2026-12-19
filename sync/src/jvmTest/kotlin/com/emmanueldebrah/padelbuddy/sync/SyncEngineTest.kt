package com.emmanueldebrah.padelbuddy.sync

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.emmanueldebrah.padelbuddy.sync.db.PadelDatabase
import java.util.Properties
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

// Background runners are driven with runCurrent()/advanceTimeBy(): advanceUntilIdle()
// does not run coroutines in backgroundScope.
class SyncEngineTest {

    private val matchId = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"

    private val match = InsertRow("matches", buildJsonObject {
        put("id", matchId)
        put("format", "doubles")
    })
    private val slot = InsertRow("match_slots", buildJsonObject {
        put("match_id", matchId)
        put("slot_number", 1)
        put("team", 1)
    })

    private fun score(id: String, team1: List<Int>, team2: List<Int>) = InsertRow("score_entries", buildJsonObject {
        put("id", id)
        put("match_id", matchId)
        put("team1_games", buildJsonArray { team1.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
        put("team2_games", buildJsonArray { team2.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } })
    })

    private val score = score("eeeeeeee-eeee-4eee-8eee-eeeeeeeeeeee", listOf(6, 6), listOf(4, 3))

    private fun TestScope.newEngine(server: FakeServer): SyncEngine {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties(), PadelDatabase.Schema)
        return SyncEngine(
            store = OutboxStore(PadelDatabase(driver), EmptyCoroutineContext),
            uploader = server,
            retryPolicy = RetryPolicy(random = Random(1)),
            clock = { testScheduler.currentTime },
        )
    }

    @Test
    fun acceptanceScoreLoggedOfflineSyncsAfterReconnect() = runTest {
        val server = FakeServer()
        val online = MutableStateFlow(false)
        val engine = newEngine(server)
        backgroundScope.launch { engine.runWhenOnline(online) }

        engine.enqueue(match)
        engine.enqueue(slot)
        engine.enqueue(score)
        runCurrent()

        assertTrue(server.rows.isEmpty(), "nothing is sent while offline")
        assertEquals(3L, engine.pendingCount.first())

        online.value = true
        runCurrent()

        assertEquals(listOf("matches", "match_slots", "score_entries"), server.tables())
        assertEquals(0L, engine.pendingCount.first())
    }

    @Test
    fun aFlakyServerBacksOffAndKeepsTheOrder() = runTest {
        val server = FakeServer().apply { transientFailures = 1 }
        val engine = newEngine(server)
        engine.enqueue(match)
        engine.enqueue(slot)

        val first = engine.syncNow()
        val waiting = assertIs<SyncOutcome.Waiting>(first.outcome)
        assertTrue(waiting.untilMillis > testScheduler.currentTime)
        assertEquals(0, first.uploaded)

        val tooSoon = engine.syncNow()
        assertIs<SyncOutcome.Waiting>(tooSoon.outcome)
        assertTrue(server.rows.isEmpty(), "the slot must not overtake its match")

        advanceTimeBy(5.minutes)
        val later = engine.syncNow()
        assertEquals(2, later.uploaded)
        assertEquals(SyncOutcome.Drained, later.outcome)
        assertEquals(listOf("matches", "match_slots"), server.tables())
    }

    @Test
    fun keepsRetryingWhileTheServerIsUnreachable() = runTest {
        val server = FakeServer().apply { reachable = false }
        val engine = newEngine(server)
        backgroundScope.launch { engine.runWhenOnline(MutableStateFlow(true)) }

        engine.enqueue(score)
        advanceTimeBy(10.minutes)
        assertTrue(server.attempts > 3, "retried ${server.attempts} times")
        assertTrue(server.rows.isEmpty())

        server.reachable = true
        advanceTimeBy(6.minutes)
        assertEquals(listOf("score_entries"), server.tables())
        assertEquals(0L, engine.pendingCount.first())
    }

    @Test
    fun comingBackOnlineSkipsTheBackoff() = runTest {
        val server = FakeServer().apply { reachable = false }
        val online = MutableStateFlow(true)
        val engine = newEngine(server)
        backgroundScope.launch { engine.runWhenOnline(online) }

        engine.enqueue(score)
        advanceTimeBy(2.minutes)
        assertTrue(server.rows.isEmpty())

        server.reachable = true
        online.value = false
        runCurrent()
        online.value = true
        runCurrent()

        assertEquals(listOf("score_entries"), server.tables(), "uploaded without waiting out the backoff")
    }

    @Test
    fun aRejectedWriteIsSetAsideAndTheQueueCarriesOn() = runTest {
        val server = FakeServer().apply { rejectedTables += "match_slots" }
        val engine = newEngine(server)
        engine.enqueue(slot)
        engine.enqueue(score)

        val report = engine.syncNow()
        assertEquals(1, report.uploaded)
        assertEquals(1, report.rejected)
        assertEquals(SyncOutcome.Drained, report.outcome)
        assertEquals(listOf("score_entries"), server.tables())

        val failed = engine.failedEntries.first()
        assertEquals(1, failed.size)
        assertEquals(slot, failed.single().write)
        assertEquals("rejected by row-level security", failed.single().lastError)

        server.rejectedTables.clear()
        engine.retryFailed()
        assertEquals(1, engine.syncNow().uploaded)
        assertTrue(engine.failedEntries.first().isEmpty())
    }

    @Test
    fun aFailedWriteCanBeDiscarded() = runTest {
        val server = FakeServer().apply { rejectedTables += "match_slots" }
        val engine = newEngine(server)
        val opId = engine.enqueue(slot)
        engine.syncNow()

        engine.discard(opId)
        assertTrue(engine.failedEntries.first().isEmpty())
        assertEquals(0L, engine.pendingCount.first())
    }

    @Test
    fun aLostReplyDoesNotCreateADuplicate() = runTest {
        val server = FakeServer().apply { loseNextReply = true }
        val engine = newEngine(server)
        engine.enqueue(score)

        assertIs<SyncOutcome.Waiting>(engine.syncNow().outcome)
        assertEquals(1, server.rows.size, "the server got it, but the phone did not hear back")

        advanceTimeBy(1.minutes)
        assertEquals(1, engine.syncNow().uploaded)
        assertEquals(1, server.rows.size, "the retry did not add a second row")
        assertEquals(0L, engine.pendingCount.first())
    }

    @Test
    fun acceptanceConflictingScoresAreBothSentNeverMerged() = runTest {
        val server = FakeServer()
        val engine = newEngine(server)
        engine.enqueue(score("aaaaaaaa-0000-4000-8000-000000000001", listOf(6, 6), listOf(4, 3)))
        engine.enqueue(score("aaaaaaaa-0000-4000-8000-000000000002", listOf(6, 3, 10), listOf(4, 6, 8)))

        assertEquals(2, engine.syncNow().uploaded)
        assertEquals(2, server.rows.count { it.first == "score_entries" })
    }

    @Test
    fun waitsForSignInThenCarriesOn() = runTest {
        val server = FakeServer().apply { signedIn = false }
        val engine = newEngine(server)
        backgroundScope.launch { engine.runWhenOnline(MutableStateFlow(true)) }

        engine.enqueue(score)
        runCurrent()
        assertEquals(1L, engine.pendingCount.first())
        assertEquals(1, server.attempts, "does not hammer the server while signed out")

        server.signedIn = true
        engine.requestSync()
        runCurrent()
        assertEquals(listOf("score_entries"), server.tables())
    }

    @Test
    fun goingOfflineMidUploadKeepsTheWrite() = runTest {
        val server = FakeServer().apply { hang = true }
        val online = MutableStateFlow(true)
        val engine = newEngine(server)
        backgroundScope.launch { engine.runWhenOnline(online) }

        engine.enqueue(score)
        runCurrent()
        online.value = false
        runCurrent()
        assertEquals(1L, engine.pendingCount.first())

        server.hang = false
        online.value = true
        runCurrent()
        assertEquals(listOf("score_entries"), server.tables())
    }

    @Test
    fun enqueuingTheSameOperationTwiceQueuesItOnce() = runTest {
        val engine = newEngine(FakeServer())
        engine.enqueue(score, opId = "op-1")
        engine.enqueue(score, opId = "op-1")
        assertEquals(1L, engine.pendingCount.first())
    }

    @Test
    fun updatesKeepTheirKeyThroughTheOutbox() = runTest {
        val server = FakeServer()
        val engine = newEngine(server)
        val update = UpdateRow(
            table = "group_members",
            key = buildJsonObject {
                put("group_id", "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa")
                put("user_id", "22222222-2222-4222-8222-222222222222")
            },
            changes = buildJsonObject { put("share_stats", true) },
        )
        engine.enqueue(update)

        assertEquals(1, engine.syncNow().uploaded)
        assertEquals(listOf(update), server.updates)
    }
}

/** An in-memory stand-in for Supabase with switches for the failures the queue must survive. */
private class FakeServer : Uploader {
    val rows = mutableListOf<Pair<String, JsonObject>>()
    val updates = mutableListOf<UpdateRow>()
    val rejectedTables = mutableSetOf<String>()
    var reachable = true
    var signedIn = true
    var hang = false
    var transientFailures = 0
    var loseNextReply = false
    var attempts = 0

    fun tables() = rows.map { it.first }

    override suspend fun upload(write: OutboxWrite): UploadResult {
        attempts++
        if (hang) awaitCancellation()
        if (!reachable) return UploadResult.RetryLater("offline")
        if (!signedIn) return UploadResult.WaitForSignIn("no session")
        if (transientFailures > 0) {
            transientFailures--
            return UploadResult.RetryLater("503 service unavailable")
        }
        if (write.table in rejectedTables) return UploadResult.Rejected("rejected by row-level security")

        return when (write) {
            is UpdateRow -> {
                updates += write
                UploadResult.Applied
            }
            is InsertRow -> {
                val key = keyOf(write.row)
                if (rows.any { (table, row) -> table == write.table && keyOf(row) == key }) {
                    UploadResult.AlreadyApplied
                } else {
                    rows += write.table to write.row
                    if (loseNextReply) {
                        loseNextReply = false
                        UploadResult.RetryLater("timeout")
                    } else {
                        UploadResult.Applied
                    }
                }
            }
        }
    }

    private fun keyOf(row: JsonObject) = row["id"] ?: (row["match_id"] to row["slot_number"])
}

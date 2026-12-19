package com.emmanueldebrah.padelbuddy.sync

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import app.cash.sqldelight.coroutines.mapToOne
import com.emmanueldebrah.padelbuddy.sync.db.Outbox
import com.emmanueldebrah.padelbuddy.sync.db.PadelDatabase
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * The outbox on the phone's SQLite database. Calls run on [ioContext] because
 * the SQLite drivers block.
 *
 * Writes to local tables and their outbox entries should happen in one
 * transaction on the same [PadelDatabase], so a crash can't leave one without
 * the other.
 */
class OutboxStore(database: PadelDatabase, private val ioContext: CoroutineContext) {
    private val queries = database.outboxQueries

    suspend fun enqueue(opId: String, write: OutboxWrite, now: Long): Unit = io { enqueueInTransaction(opId, write, now) }

    /**
     * Queues [write] on the calling thread. Call it inside a transaction on the
     * same [PadelDatabase] as the local write it belongs to.
     */
    fun enqueueInTransaction(opId: String, write: OutboxWrite, now: Long) {
        when (write) {
            is InsertRow -> queries.enqueue(opId, KIND_INSERT, write.table, encode(write.row), null, now)
            is UpdateRow -> queries.enqueue(opId, KIND_UPDATE, write.table, encode(write.changes), encode(write.key), now)
        }
    }

    suspend fun pendingCountNow(): Long = io { queries.pendingCount().executeAsOne() }

    /** Drops every queued write, e.g. on sign-out. */
    suspend fun clear(): Unit = io { queries.clearAll() }

    suspend fun nextPending(): OutboxEntry? = io { queries.nextPending().executeAsOneOrNull()?.toEntry() }

    suspend fun remove(seq: Long): Unit = io { queries.remove(seq) }

    suspend fun scheduleRetry(seq: Long, nextAttemptAt: Long, error: String): Unit =
        io { queries.scheduleRetry(nextAttemptAt = nextAttemptAt, error = error, seq = seq) }

    suspend fun markFailed(seq: Long, error: String): Unit = io { queries.markFailed(error = error, seq = seq) }

    suspend fun clearBackoff(): Unit = io { queries.clearBackoff() }

    suspend fun retryFailed(): Unit = io { queries.retryFailed() }

    suspend fun discard(opId: String): Unit = io { queries.discard(opId) }

    fun pendingCount(): Flow<Long> = queries.pendingCount().asFlow().mapToOne(ioContext)

    fun failedEntries(): Flow<List<OutboxEntry>> =
        queries.failedEntries().asFlow().mapToList(ioContext).map { rows -> rows.map { it.toEntry() } }

    private suspend fun <T> io(block: () -> T): T = withContext(ioContext) { block() }

    private fun Outbox.toEntry() = OutboxEntry(
        seq = seq,
        opId = op_id,
        write = when (kind) {
            KIND_INSERT -> InsertRow(table_name, decode(payload))
            else -> UpdateRow(table_name, decode(requireNotNull(key_filter)), decode(payload))
        },
        attempts = attempts.toInt(),
        nextAttemptAt = next_attempt_at,
        lastError = last_error,
    )

    private fun encode(obj: JsonObject) = Json.encodeToString(JsonObject.serializer(), obj)

    private fun decode(text: String) = Json.decodeFromString(JsonObject.serializer(), text)

    private companion object {
        const val KIND_INSERT = "insert"
        const val KIND_UPDATE = "update"
    }
}

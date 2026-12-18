package com.emmanueldebrah.padelbuddy.sync

import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Uploads the outbox to the server in order (ADR-010).
 *
 * The app writes locally first and calls [enqueue]; nothing at the court side
 * waits on the network. [runWhenOnline] keeps the queue draining in the
 * background. Rules:
 * * Entries upload strictly oldest first. A temporary failure stops the queue
 *   until its backoff passes, so later writes never overtake earlier ones.
 * * A write the server refuses for good moves to the failed list and the queue
 *   carries on. The user can retry or discard it.
 * * Uploads are idempotent: a row that already exists counts as done, so a
 *   retry after a lost reply never duplicates anything.
 * * Conflicting scores are never merged here. Each submission is its own row
 *   and the server flags the match as disputed.
 */
class SyncEngine(
    private val store: OutboxStore,
    private val uploader: Uploader,
    private val retryPolicy: RetryPolicy = RetryPolicy(),
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    private val mutex = Mutex()
    private val nudges = Channel<Unit>(Channel.CONFLATED)

    val pendingCount: Flow<Long> get() = store.pendingCount()
    val failedEntries: Flow<List<OutboxEntry>> get() = store.failedEntries()

    /** Queues [write] and wakes the sync loop. Enqueuing the same [opId] twice has no effect. */
    suspend fun enqueue(write: OutboxWrite, opId: String = Uuid.random().toString()): String {
        store.enqueue(opId, write, clock())
        requestSync()
        return opId
    }

    /** Wakes the sync loop, e.g. after the user signs in. */
    fun requestSync() {
        nudges.trySend(Unit)
    }

    /** Puts every failed entry back in the queue at its original position. */
    suspend fun retryFailed() {
        store.retryFailed()
        requestSync()
    }

    suspend fun discard(opId: String) = store.discard(opId)

    /** Uploads until the queue is empty or blocked. Safe to call from several places. */
    suspend fun syncNow(): SyncReport = mutex.withLock {
        var uploaded = 0
        var rejected = 0
        while (true) {
            val head = store.nextPending() ?: return SyncReport(uploaded, rejected, SyncOutcome.Drained)
            val now = clock()
            if (head.nextAttemptAt > now) {
                return SyncReport(uploaded, rejected, SyncOutcome.Waiting(head.nextAttemptAt))
            }
            when (val result = uploadSafely(head.write)) {
                UploadResult.Applied, UploadResult.AlreadyApplied -> {
                    store.remove(head.seq)
                    uploaded++
                }
                is UploadResult.RetryLater -> {
                    val at = now + retryPolicy.delayFor(head.attempts).inWholeMilliseconds
                    store.scheduleRetry(head.seq, at, result.reason)
                    return SyncReport(uploaded, rejected, SyncOutcome.Waiting(at))
                }
                is UploadResult.WaitForSignIn ->
                    return SyncReport(uploaded, rejected, SyncOutcome.NeedsSignIn)
                is UploadResult.Rejected -> {
                    store.markFailed(head.seq, result.reason)
                    rejected++
                }
            }
        }
        @Suppress("UNREACHABLE_CODE")
        error("unreachable")
    }

    /**
     * Keeps the queue draining while [online] is true. Each time the phone comes
     * back online, backoff is cleared so waiting writes go straight away. Going
     * offline cancels an upload in flight; it stays queued and is retried.
     * Never returns: launch it in a long-lived scope.
     */
    suspend fun runWhenOnline(online: Flow<Boolean>) {
        online.distinctUntilChanged().collectLatest { isOnline ->
            if (!isOnline) return@collectLatest
            store.clearBackoff()
            nudges.tryReceive() // about to sync anyway
            while (true) {
                when (val outcome = syncNow().outcome) {
                    SyncOutcome.Drained, SyncOutcome.NeedsSignIn -> nudges.receive()
                    is SyncOutcome.Waiting -> {
                        val wait = (outcome.untilMillis - clock()).coerceAtLeast(0)
                        withTimeoutOrNull(wait.milliseconds) { nudges.receive() }
                    }
                }
            }
        }
    }

    private suspend fun uploadSafely(write: OutboxWrite): UploadResult = try {
        uploader.upload(write)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        UploadResult.Rejected("unexpected error: ${e.message ?: e::class.simpleName}")
    }
}

data class SyncReport(val uploaded: Int, val rejected: Int, val outcome: SyncOutcome)

sealed interface SyncOutcome {
    /** Nothing left to upload. */
    data object Drained : SyncOutcome

    /** The oldest entry is backing off until [untilMillis]. */
    data class Waiting(val untilMillis: Long) : SyncOutcome

    /** Uploads need a signed-in user. */
    data object NeedsSignIn : SyncOutcome
}

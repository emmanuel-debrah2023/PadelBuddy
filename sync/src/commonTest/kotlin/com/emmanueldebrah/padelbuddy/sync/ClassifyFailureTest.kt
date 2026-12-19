package com.emmanueldebrah.padelbuddy.sync

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

class ClassifyFailureTest {

    @Test
    fun duplicateKeyMeansTheRowIsAlreadyThere() {
        assertEquals(UploadResult.AlreadyApplied, classifyFailure(409, "23505", "duplicate key"))
    }

    @Test
    fun missingOrExpiredSessionWaitsForSignIn() {
        assertIs<UploadResult.WaitForSignIn>(classifyFailure(401, "PGRST301", "JWT expired"))
        assertIs<UploadResult.WaitForSignIn>(classifyFailure(401, "42501", "permission denied"))
    }

    @Test
    fun serverAndRateLimitErrorsAreRetried() {
        listOf(408, 425, 429, 500, 502, 503, 504).forEach { status ->
            assertIs<UploadResult.RetryLater>(classifyFailure(status, null, "busy"), "status $status")
        }
    }

    @Test
    fun transientPostgresErrorsAreRetried() {
        listOf("40001", "40P01", "57014", "53300").forEach { code ->
            assertIs<UploadResult.RetryLater>(classifyFailure(400, code, "transient"), "code $code")
        }
    }

    @Test
    fun rowLevelSecurityAndBadDataAreRejected() {
        assertIs<UploadResult.Rejected>(classifyFailure(403, "42501", "row-level security"))
        assertIs<UploadResult.Rejected>(classifyFailure(400, "23514", "check constraint"))
        assertIs<UploadResult.Rejected>(classifyFailure(409, "23503", "foreign key"))
        assertIs<UploadResult.Rejected>(classifyFailure(404, null, "no such table"))
    }
}

class RetryPolicyTest {

    @Test
    fun delaysGrowAndStayWithinJitterBounds() {
        val policy = RetryPolicy(base = 2.seconds, max = 5.minutes, random = Random(42))
        repeat(200) { i ->
            val attempt = i % 12
            val ceiling = minOf(2.seconds * (1 shl attempt), 5.minutes)
            val delay = policy.delayFor(attempt)
            assertTrue(delay >= ceiling / 2 && delay <= ceiling, "attempt $attempt gave $delay")
        }
    }

    @Test
    fun delaysAreCapped() {
        val policy = RetryPolicy(random = Random(7))
        assertTrue(policy.delayFor(1_000) <= 5.minutes)
        assertTrue(policy.delayFor(-3) <= 2.seconds)
    }
}

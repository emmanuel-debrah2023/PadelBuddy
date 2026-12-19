package com.emmanueldebrah.padelbuddy.sync

/** Sends one write to the server. Implementations must not throw for expected failures. */
fun interface Uploader {
    suspend fun upload(write: OutboxWrite): UploadResult
}

sealed interface UploadResult {
    /** The server accepted the write. */
    data object Applied : UploadResult

    /** The server already had this row, e.g. an earlier attempt succeeded but the reply was lost. */
    data object AlreadyApplied : UploadResult

    /** Temporary problem (offline, timeout, server busy). Try again later, in order. */
    data class RetryLater(val reason: String) : UploadResult

    /** No valid session. Wait until the user signs in again. */
    data class WaitForSignIn(val reason: String) : UploadResult

    /** The server refused the write and will keep refusing it. Kept aside so the user can see it. */
    data class Rejected(val reason: String) : UploadResult
}

/**
 * Decides what a failed request means for the queue, from its HTTP status and
 * Postgres error code.
 */
fun classifyFailure(httpStatus: Int, postgresCode: String?, message: String): UploadResult = when {
    postgresCode == "23505" -> UploadResult.AlreadyApplied
    httpStatus == 401 -> UploadResult.WaitForSignIn(message)
    postgresCode in transientPostgresCodes -> UploadResult.RetryLater(message)
    httpStatus == 408 || httpStatus == 425 || httpStatus == 429 || httpStatus >= 500 ->
        UploadResult.RetryLater(message)
    else -> UploadResult.Rejected(message)
}

// Serialization failure, deadlock, statement timeout, too many connections.
private val transientPostgresCodes = setOf("40001", "40P01", "57014", "53300")

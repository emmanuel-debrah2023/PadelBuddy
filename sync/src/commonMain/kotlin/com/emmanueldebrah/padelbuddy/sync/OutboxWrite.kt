package com.emmanueldebrah.padelbuddy.sync

import kotlinx.serialization.json.JsonObject

/** A write made on the phone that still has to reach Supabase. */
sealed interface OutboxWrite {
    val table: String
}

/**
 * Insert one row. The row carries its own client-generated id, so uploading it
 * twice is harmless: the second attempt is reported as [UploadResult.AlreadyApplied].
 */
data class InsertRow(override val table: String, val row: JsonObject) : OutboxWrite

/** Update the row whose primary-key columns equal [key]. Repeating it is harmless. */
data class UpdateRow(
    override val table: String,
    val key: JsonObject,
    val changes: JsonObject,
) : OutboxWrite {
    init {
        require(key.isNotEmpty()) { "an update needs a key" }
        require(changes.isNotEmpty()) { "an update needs changes" }
    }
}

/** An entry in the local outbox. */
data class OutboxEntry(
    val seq: Long,
    val opId: String,
    val write: OutboxWrite,
    val attempts: Int,
    val nextAttemptAt: Long,
    val lastError: String?,
)

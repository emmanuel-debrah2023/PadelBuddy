package com.emmanueldebrah.padelbuddy.sync

import io.github.jan.supabase.SupabaseClient
import io.github.jan.supabase.exceptions.RestException
import io.github.jan.supabase.postgrest.exception.PostgrestRestException
import io.github.jan.supabase.postgrest.from
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.io.IOException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Uploads outbox writes through PostgREST, so row-level security applies to every one. */
class SupabaseUploader(private val client: SupabaseClient) : Uploader {

    override suspend fun upload(write: OutboxWrite): UploadResult = try {
        when (write) {
            is InsertRow -> insert(write)
            is UpdateRow -> update(write)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: PostgrestRestException) {
        classifyFailure(e.statusCode, e.code, e.error)
    } catch (e: RestException) {
        classifyFailure(e.statusCode, null, e.error)
    } catch (e: IOException) {
        // Offline, DNS failure, timeout: Ktor reports all of these as IOException.
        UploadResult.RetryLater(e.message ?: "network error")
    }

    private suspend fun insert(write: InsertRow): UploadResult {
        client.from(write.table).insert(body = JsonArray(listOf(write.row))) {
            // Columns left out of the row get their database default, not null.
            defaultToNull = false
        }
        return UploadResult.Applied
    }

    private suspend fun update(write: UpdateRow): UploadResult {
        val updated = client.from(write.table).update(body = write.changes) {
            select()
            filter {
                write.key.forEach { (column, value) ->
                    eq(column, (value as JsonPrimitive).content)
                }
            }
        }.decodeList<JsonObject>()
        // PostgREST reports success when no row matched, e.g. when row-level
        // security hides it, so check that something changed.
        return if (updated.isEmpty()) {
            UploadResult.Rejected("no row in ${write.table} matched ${write.key} that you can change")
        } else {
            UploadResult.Applied
        }
    }
}

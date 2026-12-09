package com.jcm.vetterment.supabase

import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.features.data_models.FollowUpRequest
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Shown when the 20261209010000 SQL has not been run yet. */
internal const val FOLLOW_UP_SQL_MISSING =
    "Follow-up requests aren't set up on the server yet. Ask the admin to run the latest database update."
internal const val SURGERY_SQL_MISSING =
    "Surgery estimates aren't set up on the server yet. Ask the admin to run the latest database update."

/**
 * Follow-up links between cases (cases.previous_case_id / root_case_id), the
 * surgery estimate on a case, and vet-to-owner follow-up visit requests.
 * Every write checks that a row actually changed (0-row updates are failures).
 */
object FollowUpData {

    // ─── Case links ───────────────────────────────────────────────────────

    /** Earlier cases this case can be marked as a follow-up of (same pet, older, not itself or its follow-ups). */
    suspend fun linkCandidates(case: Case): List<Case> {
        val id = case.id ?: return emptyList()
        return GetCaseData.getCasesForPet(case.pet_id, reportFailure = true)
            .filter { it.id != null && it.id != id && it.previous_case_id != id && it.root_case_id != id }
            .filter { other -> (other.created_at ?: "") <= (case.created_at ?: "￿") }
    }

    /** Sets (or clears, with null) the earlier case this case follows up. */
    suspend fun setPreviousCase(caseId: String, previous: Case?): Case {
        val body = buildJsonObject {
            if (previous?.id == null) {
                put("previous_case_id", JsonNull)
                put("root_case_id", JsonNull)
            } else {
                put("previous_case_id", previous.id)
                put("root_case_id", previous.root_case_id ?: previous.id)
            }
        }
        return updateCase(caseId, body, "Unable to confirm the link. Check the case before retrying.")
    }

    /** Cases recorded as follow-ups of [caseId]. */
    suspend fun followUpsOf(caseId: String): List<Case> = try {
        SupabaseClient.client.from("cases").select {
            filter { eq("previous_case_id", caseId) }
            order("created_at", Order.ASCENDING)
        }.decodeList<Case>()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        e.printStackTrace()
        emptyList()
    }

    // ─── Surgery estimate ─────────────────────────────────────────────────

    suspend fun setSurgeryEstimate(caseId: String, type: String?, minutes: Int?): Case {
        val body = buildJsonObject {
            if (type.isNullOrBlank()) put("surgery_type", JsonNull) else put("surgery_type", type.trim())
            if (minutes == null) put("surgery_minutes", JsonNull) else put("surgery_minutes", minutes)
        }
        return updateCase(caseId, body, "Unable to confirm the surgery estimate. Check the case before retrying.",
            missingColumnMessage = SURGERY_SQL_MISSING)
    }

    private suspend fun updateCase(
        caseId: String,
        body: kotlinx.serialization.json.JsonObject,
        failure: String,
        missingColumnMessage: String? = null
    ): Case {
        val rows = try {
            SupabaseClient.client.from("cases").update(body) {
                filter { eq("id", caseId) }
                select()
            }.decodeList<Case>()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            e.printStackTrace()
            throw IllegalStateException(friendlyError(e, missingColumnMessage) ?: failure)
        }
        return rows.firstOrNull() ?: throw IllegalStateException(failure)
    }

    // ─── Follow-up visit requests ─────────────────────────────────────────

    suspend fun requestFollowUp(caseId: String, dueDate: String?, message: String?): FollowUpRequest = try {
        SupabaseClient.client.from("follow_up_requests")
            .insert(FollowUpRequest(
                case_id = caseId,
                due_date = dueDate?.trim()?.ifBlank { null },
                message = message?.trim()?.ifBlank { null }
            )) { select() }
            .decodeSingle<FollowUpRequest>()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        e.printStackTrace()
        throw IllegalStateException(friendlyError(e, FOLLOW_UP_SQL_MISSING)
            ?: "Unable to confirm the request. Check the case before retrying.")
    }

    /** Requests for one case, newest first. Empty when the table isn't there yet. */
    suspend fun requestsForCase(caseId: String): List<FollowUpRequest> = readRequests { eq("case_id", caseId) }

    /** Open requests for the signed-in owner (RLS limits rows to their pets). */
    suspend fun openRequestsForOwner(ownerId: String): List<FollowUpRequest> =
        readRequests { eq("owner_id", ownerId) }.filter { it.isOpen }

    suspend fun acknowledge(requestId: String): FollowUpRequest = setStatus(requestId, FollowUpRequest.STATUS_ACKNOWLEDGED)

    suspend fun cancel(requestId: String): FollowUpRequest = setStatus(requestId, FollowUpRequest.STATUS_CANCELLED)

    private suspend fun setStatus(requestId: String, status: String): FollowUpRequest {
        val rows = try {
            SupabaseClient.client.from("follow_up_requests")
                .update(buildJsonObject { put("status", status) }) {
                    filter { eq("id", requestId) }
                    select()
                }.decodeList<FollowUpRequest>()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            e.printStackTrace()
            throw IllegalStateException(friendlyError(e, FOLLOW_UP_SQL_MISSING) ?: "Unable to update the request.")
        }
        return rows.firstOrNull() ?: throw IllegalStateException("Unable to update the request.")
    }

    private suspend fun readRequests(
        where: io.github.jan.supabase.postgrest.query.filter.PostgrestFilterBuilder.() -> Unit
    ): List<FollowUpRequest> = try {
        SupabaseClient.client.from("follow_up_requests").select {
            filter(where)
            order("created_at", Order.DESCENDING)
        }.decodeList<FollowUpRequest>()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        android.util.Log.w("FollowUpData", "follow_up_requests read failed: ${e.message}")
        emptyList()
    }

    /** Database messages raised by our triggers, or the "not set up" message for a missing table/column. */
    private fun friendlyError(e: Exception, missing: String?): String? {
        val text = e.message.orEmpty()
        return when {
            missing != null && (text.contains("does not exist", true) || text.contains("schema cache", true) ||
                text.contains("PGRST204") || text.contains("PGRST205") || text.contains("42P01") ||
                text.contains("42703")) -> missing
            text.contains("CASE_LOCKED") -> "Only the veterinarian who claimed this case can change it."
            text.contains("Only a veterinarian", true) -> "Only a veterinarian can do this."
            else -> null
        }
    }
}

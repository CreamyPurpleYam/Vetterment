package com.jcm.vetterment.supabase

import com.jcm.vetterment.features.data_models.Medication
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Order

object GetMedicationData {
    suspend fun activePrescriptionCaseIds(caseIds: List<String>, date: String): Set<String> =
        caseIds.distinct().chunked(50).flatMap { ids ->
            SupabaseClient.client.from("medications").select {
                filter {
                    isIn("case_id", ids)
                    eq("is_active", true)
                    lte("start_date", date)
                }
            }.decodeList<Medication>().filter { it.end_date == null || it.end_date >= date }
        }.mapTo(mutableSetOf()) { it.case_id }

    /**
     * Fetch all medications for a given case, ordered by creation date ascending.
     */
    suspend fun getMedicationsForCase(caseId: String): List<Medication> {
        if (caseId.isBlank()) return emptyList()
        return try {
            SupabaseClient.client
                .from("medications")
                .select {
                    filter { eq("case_id", caseId) }
                    order("created_at", Order.ASCENDING)
                }
                .decodeList<Medication>()
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    /**
     * Insert a new medication record.
     * Automatically stamps the current user as prescribed_by.
     * Returns the inserted record, or null on failure.
     */
    suspend fun addMedication(medication: Medication): Medication? {
        val currentUser = SupabaseClient.client.auth.currentUserOrNull() ?: return null
        return try {
            SupabaseClient.client
                .from("medications")
                .insert(medication.copy(prescribed_by = currentUser.id)) { select() }
                .decodeSingle<Medication>()
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /**
     * Soft-delete: set is_active = false for a medication.
     * Returns true on success, false on failure.
     */
    suspend fun deactivateMedication(medicationId: String): Boolean {
        return try {
            val updated = SupabaseClient.client
                .from("medications")
                .update(mapOf("is_active" to false)) {
                    filter { eq("id", medicationId) }
                    select()
                }
                .decodeList<Medication>()
            updated.isNotEmpty()
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }
}

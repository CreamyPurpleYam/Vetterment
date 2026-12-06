package com.jcm.vetterment.supabase

import com.jcm.vetterment.features.data_models.Prescription
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.serialization.Serializable

/**
 * Prescriptions (table: prescriptions). This is the single source for a pet's
 * medicines; the old per-case medications table is no longer used.
 * Vets and the head vet prescribe/edit/stop; everyone else only reads
 * (enforced by RLS in 20261206000000_prescriptions.sql).
 *
 * A missing table (SQL not run yet) is treated as "no prescriptions".
 */
object GetPrescriptionData {

    /** Thrown by writes when the prescriptions table hasn't been created yet. */
    class NotSetUpException : Exception("Prescriptions are not set up on the server yet.")

    /** All prescriptions for one pet, newest start first. Throws when [reportFailure] is true. */
    suspend fun getPrescriptionsForPet(petId: String, reportFailure: Boolean = false): List<Prescription> {
        if (petId.isBlank()) return emptyList()
        return read(reportFailure) {
            SupabaseClient.client.from(TABLE).select {
                filter { eq("pet_id", petId) }
                order("start_date", Order.DESCENDING)
            }.decodeList<Prescription>()
        }
    }

    /** All prescriptions for several pets (owner dashboard, reminders). */
    suspend fun getPrescriptionsForPets(petIds: List<String>, reportFailure: Boolean = false): List<Prescription> {
        val ids = petIds.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return emptyList()
        return read(reportFailure) {
            ids.chunked(50).flatMap { chunk ->
                SupabaseClient.client.from(TABLE).select {
                    filter { isIn("pet_id", chunk) }
                }.decodeList<Prescription>()
            }
        }
    }

    /** Prescriptions written under one medical case. */
    suspend fun getPrescriptionsForCase(caseId: String, reportFailure: Boolean = false): List<Prescription> {
        if (caseId.isBlank()) return emptyList()
        return read(reportFailure) {
            SupabaseClient.client.from(TABLE).select {
                filter { eq("case_id", caseId) }
                order("start_date", Order.DESCENDING)
            }.decodeList<Prescription>()
        }
    }

    /** Every prescription the user can see (clinic overview). Empty if the table is missing. */
    suspend fun getAllPrescriptions(): List<Prescription> = read(reportFailure = true) {
        val pageSize = 100
        val rows = mutableListOf<Prescription>()
        do {
            val page = SupabaseClient.client.from(TABLE).select {
                order("id", Order.ASCENDING)
                range(rows.size.toLong(), (rows.size + pageSize - 1).toLong())
            }.decodeList<Prescription>()
            rows.addAll(page)
        } while (page.size == pageSize)
        rows
    }

    /** Case ids that have a prescription being given on [date] (yyyy-MM-dd). */
    suspend fun activePrescriptionCaseIds(caseIds: List<String>, date: String): Set<String> {
        val ids = caseIds.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return emptySet()
        val day = java.time.LocalDate.parse(date.take(10))
        return read(reportFailure = true) {
            ids.chunked(50).flatMap { chunk ->
                SupabaseClient.client.from(TABLE).select {
                    filter { isIn("case_id", chunk); eq("is_active", true) }
                }.decodeList<Prescription>()
            }
        }.filter { PrescriptionSchedule.isActiveOn(it, day) }.mapNotNullTo(mutableSetOf()) { it.case_id }
    }

    @Serializable
    private data class PrescriptionInsert(
        val pet_id: String,
        val case_id: String?,
        val medicine_name: String,
        val dose: String,
        val frequency: String,
        val dose_times: List<String>,
        val duration_days: Int?,
        val start_date: String,
        val instructions: String?,
        val prescribed_by: String
    )

    /**
     * Prescribe a medicine. The signed-in vet is stamped as prescribed_by.
     * Returns the saved row, or null when the insert did not land.
     * Throws [NotSetUpException] when the table doesn't exist yet.
     */
    suspend fun addPrescription(prescription: Prescription): Prescription? {
        val currentUser = SupabaseClient.client.auth.currentUserOrNull() ?: return null
        return write {
            SupabaseClient.client.from(TABLE).insert(
                PrescriptionInsert(
                    pet_id = prescription.pet_id,
                    case_id = prescription.case_id,
                    medicine_name = prescription.medicine_name,
                    dose = prescription.dose,
                    frequency = prescription.frequency,
                    dose_times = prescription.dose_times,
                    duration_days = prescription.duration_days,
                    start_date = prescription.start_date,
                    instructions = prescription.instructions,
                    prescribed_by = currentUser.id
                )
            ) { select() }.decodeSingle<Prescription>()
        }
    }

    @Serializable
    private data class PrescriptionUpdate(
        val medicine_name: String,
        val dose: String,
        val frequency: String,
        val dose_times: List<String>,
        val duration_days: Int?,
        val start_date: String,
        val instructions: String?
    )

    /**
     * Edit a prescription (prescriber and case are kept). PostgREST reports a
     * 0-row update as success, so the returned rows are checked.
     */
    suspend fun updatePrescription(prescription: Prescription): Prescription? {
        val id = prescription.id ?: return null
        return write {
            SupabaseClient.client.from(TABLE).update(
                PrescriptionUpdate(
                    medicine_name = prescription.medicine_name,
                    dose = prescription.dose,
                    frequency = prescription.frequency,
                    dose_times = prescription.dose_times,
                    duration_days = prescription.duration_days,
                    start_date = prescription.start_date,
                    instructions = prescription.instructions
                )
            ) {
                filter { eq("id", id) }
                select()
            }.decodeList<Prescription>().firstOrNull()
        }
    }

    @Serializable
    private data class StopUpdate(val is_active: Boolean)

    /** Stop (discontinue) a prescription. Returns the updated row, or null if it didn't land. */
    suspend fun stopPrescription(prescriptionId: String): Prescription? = write {
        SupabaseClient.client.from(TABLE).update(StopUpdate(is_active = false)) {
            filter { eq("id", prescriptionId) }
            select()
        }.decodeList<Prescription>().firstOrNull()
    }

    // ─── Functions ──────────────────────────────────────────────────────────

    private const val TABLE = "prescriptions"

    private suspend fun <T> read(reportFailure: Boolean, block: suspend () -> List<T>): List<T> =
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            // No prescriptions table yet (SQL not run) means no records, not a load failure.
            if (reportFailure && !isMissingTable(e)) throw e
            emptyList()
        }

    private suspend fun <T> write(block: suspend () -> T?): T? =
        try {
            block()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            if (isMissingTable(e)) throw NotSetUpException()
            null
        }

    /** True when PostgREST reports the prescriptions table doesn't exist (PGRST205 / 42P01). */
    private fun isMissingTable(e: Exception): Boolean {
        val message = e.message.orEmpty()
        return message.contains("PGRST205") ||
            message.contains("Could not find the table", ignoreCase = true) ||
            message.contains("42P01") ||
            (message.contains("relation", ignoreCase = true) && message.contains("does not exist", ignoreCase = true))
    }
}

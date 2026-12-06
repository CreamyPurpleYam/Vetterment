package com.jcm.vetterment.supabase

import com.jcm.vetterment.features.data_models.Vaccination
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.serialization.Serializable

/**
 * Vaccination records (table: vaccinations).
 * Vets and the head vet record/edit doses; everyone else only reads them
 * (enforced by RLS in 20261205000000_vaccinations.sql).
 */
object GetVaccinationData {

    /** All doses for one pet, newest first. Throws when [reportFailure] is true. */
    suspend fun getVaccinationsForPet(petId: String, reportFailure: Boolean = false): List<Vaccination> {
        if (petId.isBlank()) return emptyList()
        return try {
            SupabaseClient.client
                .from("vaccinations")
                .select {
                    filter { eq("pet_id", petId) }
                    order("date_given", Order.DESCENDING)
                }
                .decodeList<Vaccination>()
        } catch (e: Exception) {
            e.printStackTrace()
            // No vaccinations table yet (SQL not run) means no records, not a load failure.
            if (reportFailure && !isMissingTable(e)) throw e
            emptyList()
        }
    }

    /** True when PostgREST reports the vaccinations table doesn't exist (PGRST205 / 42P01). */
    private fun isMissingTable(e: Exception): Boolean {
        val message = e.message.orEmpty()
        return message.contains("PGRST205") ||
            message.contains("Could not find the table", ignoreCase = true) ||
            message.contains("42P01") ||
            (message.contains("relation", ignoreCase = true) && message.contains("does not exist", ignoreCase = true))
    }

    /** All doses for several pets (owner dashboard reminders). */
    suspend fun getVaccinationsForPets(petIds: List<String>): List<Vaccination> {
        val ids = petIds.filter { it.isNotBlank() }.distinct()
        if (ids.isEmpty()) return emptyList()
        return try {
            ids.chunked(50).flatMap { chunk ->
                SupabaseClient.client
                    .from("vaccinations")
                    .select { filter { isIn("pet_id", chunk) } }
                    .decodeList<Vaccination>()
            }
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    /**
     * Record a new dose. The signed-in vet is stamped as administered_by.
     * Returns the saved row, or null when the insert did not land.
     */
    suspend fun addVaccination(vaccination: Vaccination): Vaccination? {
        val currentUser = SupabaseClient.client.auth.currentUserOrNull() ?: return null
        return try {
            SupabaseClient.client
                .from("vaccinations")
                .insert(vaccination.copy(id = null, administered_by = currentUser.id, created_at = null, updated_at = null)) {
                    select()
                }
                .decodeSingle<Vaccination>()
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    @Serializable
    private data class VaccinationUpdate(
        val vaccine_name: String,
        val dose_number: Int,
        val date_given: String,
        val next_due_date: String?,
        val batch_number: String?,
        val manufacturer: String?,
        val notes: String?
    )

    /**
     * Edit an existing dose (administered_by is kept). PostgREST reports a
     * 0-row update as success, so the returned rows are checked.
     */
    suspend fun updateVaccination(vaccination: Vaccination): Vaccination? {
        val id = vaccination.id ?: return null
        return try {
            SupabaseClient.client
                .from("vaccinations")
                .update(
                    VaccinationUpdate(
                        vaccine_name = vaccination.vaccine_name,
                        dose_number = vaccination.dose_number,
                        date_given = vaccination.date_given,
                        next_due_date = vaccination.next_due_date,
                        batch_number = vaccination.batch_number,
                        manufacturer = vaccination.manufacturer,
                        notes = vaccination.notes
                    )
                ) {
                    filter { eq("id", id) }
                    select()
                }
                .decodeList<Vaccination>()
                .firstOrNull()
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }
}

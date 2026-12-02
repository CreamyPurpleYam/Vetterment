package com.jcm.vetterment.supabase

import com.jcm.vetterment.features.data_models.*
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.query.Order
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

internal const val CONFINED = "Confined"
internal const val READY_FOR_PICKUP = "Ready for pickup"
internal const val NO_ONGOING_CARE = "No ongoing care"

internal fun clinicDate(): String = LocalDate.now(ZoneId.of("Asia/Manila")).toString()

internal data class ClinicalOverview(
    val patients: List<PatientListItem>,
    val appointments: List<Appointment>
)

internal suspend fun loadClinicalOverview(): ClinicalOverview = coroutineScope {
    val today = clinicDate()
    val pets = async { readClinicalRows<Pet>("pets") }
    val cases = async { readClinicalRows<Case>("cases") }
    val appointments = async {
        readClinicalRows<Appointment>("appointments")
            .sortedWith(compareBy({ it.appointment_date }, { it.appointment_time }))
    }
    val medications = async { readClinicalRows<Medication>("medications") }

    val petRows = pets.await()
    val owners = petRows.map { it.owner_id }.distinct().chunked(50)
        .fold(emptyMap<String, Profile>()) { profiles, ids ->
            profiles + GetProfileData.getProfilesByIds(ids, reportFailure = true)
        }
    val casesByPet = cases.await().groupBy { it.pet_id }
    val appointmentsByPet = appointments.await().groupBy { it.pet_id }
    val ongoingMedicationCases = medications.await().filter {
        it.is_active && it.start_date <= today && (it.end_date == null || it.end_date >= today)
    }.mapTo(mutableSetOf()) { it.case_id }

    val patients = petRows.mapNotNull { pet ->
        val id = pet.id ?: return@mapNotNull null
        val history = casesByPet[id].orEmpty()
        val status = activePatientStatus(
            history, appointmentsByPet[id].orEmpty(), ongoingMedicationCases, today
        )
        PatientListItem(id, pet.name, pet.species, pet.breed, pet.owner_id,
            owners[pet.owner_id]?.full_name ?: "Owner unavailable", status, pet.photo_url)
    }.sortedWith(compareBy({ it.pet_name.lowercase() }, { it.pet_id }))

    ClinicalOverview(patients, appointments.await())
}

private fun activePatientStatus(
    cases: List<Case>,
    appointments: List<Appointment>,
    ongoingMedicationCases: Set<String>,
    today: String
): String = when {
    cases.any { it.current_status == "DISCHARGED" && it.actual_discharge_date.isNullOrBlank() } ->
        READY_FOR_PICKUP
    cases.any { it.current_status == "SURGERY" } -> "In surgery"
    cases.any { it.case_type == "SURGERY" && it.current_status == "PRE_OP" } -> "Preparing for surgery"
    cases.any { it.current_status in setOf("CONFINED", "ADMISSION") ||
        it.case_type == "CONFINEMENT" && it.current_status == "TREATMENT" } -> CONFINED
    cases.any { it.current_status in setOf("RECOVERY", "RECOVERING") } -> "Recovering at clinic"
    cases.any {
        it.current_status in setOf("DISCHARGED", "COMPLETED") && it.id in ongoingMedicationCases
    } -> "Recovering at home"
    appointments.any {
        it.appointment_type == "CONSULTATION" && it.appointment_date >= today &&
            it.status in setOf("PENDING", "CONFIRMED", "RESCHEDULED") &&
            it.notes?.startsWith("Follow-up checkup scheduled by the clinic", ignoreCase = true) == true
    } -> "Follow-up consultation"
    else -> NO_ONGOING_CARE
}

private suspend inline fun <reified T : Any> readClinicalRows(table: String): List<T> {
    val pageSize = 100
    val rows = mutableListOf<T>()
    do {
        val page = SupabaseClient.client.from(table).select {
            order("id", Order.ASCENDING)
            range(rows.size.toLong(), (rows.size + pageSize - 1).toLong())
        }.decodeList<T>()
        rows.addAll(page)
    } while (page.size == pageSize)
    return rows
}

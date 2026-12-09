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
internal const val EMERGENCY_CARE = "Emergency care"
internal const val UNDER_CARE = "Under care"

internal fun clinicDate(): String = LocalDate.now(ZoneId.of("Asia/Manila")).toString()

internal data class ClinicalOverview(
    val patients: List<PatientListItem>,
    val appointments: List<Appointment>,
    val cases: List<Case> = emptyList(),
    val petsById: Map<String, Pet> = emptyMap()
)

internal suspend fun loadClinicalOverview(): ClinicalOverview = coroutineScope {
    val today = clinicDate()
    val pets = async { readClinicalRows<Pet>("pets") }
    val cases = async { readClinicalRows<Case>("cases") }
    val appointments = async {
        readClinicalRows<Appointment>("appointments")
            .sortedWith(compareBy({ it.appointment_date }, { it.appointment_time }))
    }
    // Missing prescriptions table (SQL not run yet) reads as empty, not a failure.
    val prescriptions = async { GetPrescriptionData.getAllPrescriptions() }

    val petRows = pets.await()
    val owners = petRows.map { it.owner_id }.distinct().chunked(50)
        .fold(emptyMap<String, Profile>()) { profiles, ids ->
            profiles + GetProfileData.getProfilesByIds(ids, reportFailure = true)
        }
    val casesByPet = cases.await().groupBy { it.pet_id }
    val appointmentsByPet = appointments.await().groupBy { it.pet_id }
    val todayDate = LocalDate.parse(today)
    val ongoingMedicationCases = prescriptions.await()
        .filter { PrescriptionSchedule.isActiveOn(it, todayDate) }
        .mapNotNullTo(mutableSetOf()) { it.case_id }

    val patients = petRows.mapNotNull { pet ->
        val id = pet.id ?: return@mapNotNull null
        val history = casesByPet[id].orEmpty()
        val status = activePatientStatus(
            history, appointmentsByPet[id].orEmpty(), ongoingMedicationCases, today
        )
        PatientListItem(id, pet.name, pet.species, pet.breed, pet.owner_id,
            owners[pet.owner_id]?.full_name ?: "Owner unavailable", status, pet.photo_url)
    }.sortedWith(compareBy({ it.pet_name.lowercase() }, { it.pet_id }))

    ClinicalOverview(
        patients, appointments.await(), cases.await(),
        petRows.mapNotNull { pet -> pet.id?.let { it to pet } }.toMap()
    )
}

private fun activePatientStatus(
    cases: List<Case>,
    appointments: List<Appointment>,
    ongoingMedicationCases: Set<String>,
    today: String
): String {
    // Same active rule as the pet profile (isActiveMedicalCase), so a pet with
    // an open case never shows as "No ongoing care" here.
    val active = cases.filter { it.isActiveMedicalCase() }
    return when {
        active.any { it.current_status == "DISCHARGED" } -> READY_FOR_PICKUP
        active.any { it.current_status == "SURGERY" } -> "In surgery"
        active.any { it.case_type == "SURGERY" && it.current_status == "PRE_OP" } -> "Preparing for surgery"
        active.any { it.current_status in setOf("CONFINED", "ADMISSION") ||
            it.case_type == "CONFINEMENT" && it.current_status == "TREATMENT" } -> CONFINED
        active.any { it.current_status in setOf("RECOVERY", "RECOVERING") } -> "Recovering at clinic"
        active.any { it.case_type == "EMERGENCY" } -> EMERGENCY_CARE
        // Any other open case (older record types) still counts as active care.
        active.isNotEmpty() -> UNDER_CARE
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
}

internal suspend inline fun <reified T : Any> readClinicalRows(table: String): List<T> {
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

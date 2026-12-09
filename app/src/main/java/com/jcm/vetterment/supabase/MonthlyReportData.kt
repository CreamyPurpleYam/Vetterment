package com.jcm.vetterment.supabase

import com.jcm.vetterment.features.data_models.*
import com.jcm.vetterment.features.staff.cases.CaseStages
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope

/** One vet's work in the report month. */
internal data class VetMonthCounts(
    val vet: Profile,
    val visitsRecorded: Int,
    val casesClaimed: Int
)

/** Head vet monthly report (in-app only). Counts are for one clinic month (Asia/Manila). */
internal data class MonthlyReport(
    val month: YearMonth,
    val totalAppointments: Int,
    val appointmentsByStatus: List<Pair<String, Int>>,
    val appointmentsByType: List<Pair<String, Int>>,
    val completedVisits: Int,
    val casesOpenedByType: List<Pair<String, Int>>,
    val casesDischargedByType: List<Pair<String, Int>>,
    val vaccinationsGiven: Int,
    val prescriptionsIssued: Int,
    val newPatients: Int,
    val perVet: List<VetMonthCounts>
)

private val CLINIC_ZONE: ZoneId = ZoneId.of("Asia/Manila")

/** Clinic-local date of a stored date ("2026-12-06") or timestamp, or null. */
internal fun clinicLocalDate(value: String?): LocalDate? {
    val raw = value?.trim().orEmpty()
    if (raw.isEmpty()) return null
    if (raw.length <= 10) return runCatching { LocalDate.parse(raw) }.getOrNull()
    Appointment.parseTimestamp(raw)?.let { return Instant.ofEpochMilli(it).atZone(CLINIC_ZONE).toLocalDate() }
    return runCatching { LocalDate.parse(raw.take(10)) }.getOrNull()
}

private fun String?.inMonth(month: YearMonth): Boolean =
    clinicLocalDate(this)?.let { YearMonth.from(it) == month } == true

/**
 * Builds the report from the same tables the clinical overview reads; no
 * report-specific SQL. Throws when the core tables can't be read.
 */
internal suspend fun loadMonthlyReport(month: YearMonth): MonthlyReport = coroutineScope {
    val appointmentsAsync = async { readClinicalRows<Appointment>("appointments") }
    val casesAsync = async { readClinicalRows<Case>("cases") }
    val progressAsync = async { readClinicalRows<CaseProgress>("case_progress") }
    val petsAsync = async { readClinicalRows<Pet>("pets") }
    val prescriptionsAsync = async { GetPrescriptionData.getAllPrescriptions() }
    // A missing vaccinations table (SQL not run yet) reads as no doses.
    val vaccinationsAsync = async {
        try {
            readClinicalRows<Vaccination>("vaccinations")
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }
    val staffAsync = async { GetProfileData.getAllStaff(reportFailure = true) }

    val appointments = appointmentsAsync.await().filter { it.appointment_date.inMonth(month) }
    val cases = casesAsync.await()
    val casesById = cases.mapNotNull { c -> c.id?.let { it to c } }.toMap()

    // A visit record: a no-timeline case saved COMPLETED, dated by its visit date.
    val visits = cases.filter {
        !CaseStages.hasTimeline(it.case_type) && it.current_status == "COMPLETED" &&
            (it.admission_date ?: it.created_at).inMonth(month)
    }
    val openedCases = cases.filter { CaseStages.hasTimeline(it.case_type) && it.created_at.inMonth(month) }
    // Discharged = the month the case reached its Discharge stage (first entry per case).
    val dischargedCases = progressAsync.await()
        .filter { it.status == "DISCHARGED" }
        .groupBy { it.case_id }
        .mapNotNull { (caseId, entries) ->
            val first = entries.mapNotNull { clinicLocalDate(it.recorded_at) }.minOrNull()
            casesById[caseId]?.takeIf { first != null && YearMonth.from(first) == month }
        }

    val vets = staffAsync.await().filter { Roles.isVetLevel(it.role) }
    val perVet = vets.map { vet ->
        VetMonthCounts(
            vet = vet,
            visitsRecorded = visits.count { it.assigned_vet_id == vet.id },
            casesClaimed = openedCases.count { it.assigned_vet_id == vet.id }
        )
    }.filter { it.vet.deactivated_at == null || it.visitsRecorded + it.casesClaimed > 0 }
        .sortedWith(compareByDescending<VetMonthCounts> { it.visitsRecorded + it.casesClaimed }
            .thenBy { it.vet.full_name.lowercase() })

    MonthlyReport(
        month = month,
        totalAppointments = appointments.size,
        appointmentsByStatus = appointments.groupingBy { it.status }.eachCount().toSortedPairs(),
        appointmentsByType = appointments.groupingBy { it.appointment_type }.eachCount().toSortedPairs(),
        completedVisits = visits.size,
        casesOpenedByType = openedCases.groupingBy { it.case_type }.eachCount().toSortedPairs(),
        casesDischargedByType = dischargedCases.groupingBy { it.case_type }.eachCount().toSortedPairs(),
        vaccinationsGiven = vaccinationsAsync.await().count { it.date_given.inMonth(month) },
        prescriptionsIssued = prescriptionsAsync.await().count { (it.created_at ?: it.start_date).inMonth(month) },
        newPatients = petsAsync.await().count { it.created_at.inMonth(month) },
        perVet = perVet
    )
}

private fun Map<String, Int>.toSortedPairs(): List<Pair<String, Int>> =
    entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
        .map { it.key to it.value }

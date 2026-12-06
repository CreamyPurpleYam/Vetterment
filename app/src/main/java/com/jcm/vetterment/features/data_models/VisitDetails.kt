package com.jcm.vetterment.features.data_models

/**
 * What a vet records at a visit: vitals, complaint, findings, diagnosis and plan.
 * Stored on the case (cases table); plan is the case's treatment_plan and the
 * visit date is its admission_date.
 */
data class VisitDetails(
    val visitDate: String,              // yyyy-MM-dd
    val weightKg: Double? = null,
    val temperatureC: Double? = null,
    val heartRateBpm: Int? = null,
    val respiratoryRate: Int? = null,
    val chiefComplaint: String? = null,
    val examFindings: String? = null,
    val diagnosis: String? = null,
    val plan: String? = null
)

/** The visit details already recorded on a case. */
fun Case.toVisitDetails(fallbackDate: String): VisitDetails = VisitDetails(
    visitDate = admission_date?.take(10) ?: created_at?.take(10) ?: fallbackDate,
    weightKg = weight_kg,
    temperatureC = temperature_c,
    heartRateBpm = heart_rate_bpm,
    respiratoryRate = respiratory_rate,
    chiefComplaint = chief_complaint,
    examFindings = exam_findings,
    diagnosis = diagnosis,
    plan = treatment_plan
)

/** True once any vital sign, complaint or finding has been recorded on the case. */
fun Case.hasVisitDetails(): Boolean =
    listOf(weight_kg, temperature_c, heart_rate_bpm, respiratory_rate).any { it != null } ||
        listOf(chief_complaint, exam_findings).any { !it.isNullOrBlank() }

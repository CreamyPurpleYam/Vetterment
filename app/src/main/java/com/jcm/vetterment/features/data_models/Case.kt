package com.jcm.vetterment.features.data_models

import kotlinx.serialization.Serializable

@Serializable
data class Case(
    val id: String? = null,
    val pet_id: String,
    val case_type: String,
    val current_status: String = "QUEUED",
    val appointment_id: String? = null,       // appointment that created this case (if any)
    val previous_case_id: String? = null,     // direct predecessor in a follow-up chain
    val root_case_id: String? = null,         // original case that started the chain
    val assigned_vet_id: String? = null,
    val assigned_nurse_id: String? = null,
    val assigned_assistant_id: String? = null,
    val diagnosis: String? = null,
    val treatment_plan: String? = null,
    val medication_instructions: String? = null,
    val notes: String? = null,
    val discharge_summary: String? = null,
    val admission_date: String? = null,
    val expected_discharge_date: String? = null,
    val actual_discharge_date: String? = null,
    val created_by: String? = null,
    val created_at: String? = null,
    val updated_at: String? = null,
    // Visit details recorded by the vet (20261206020000_case_visit_details.sql).
    // Null defaults are not sent on insert, so case creation works before that SQL runs.
    val weight_kg: Double? = null,
    val temperature_c: Double? = null,
    val heart_rate_bpm: Int? = null,
    val respiratory_rate: Int? = null,
    val chief_complaint: String? = null,
    val exam_findings: String? = null,
    // Surgery procedure and estimated minutes (20261209010000). Null until that SQL runs.
    val surgery_type: String? = null,
    val surgery_minutes: Int? = null
)
package com.jcm.vetterment.features.data_models

import kotlinx.serialization.Serializable

/** One medicine prescribed to one pet (table: prescriptions). */
@Serializable
data class Prescription(
    val id: String? = null,
    val pet_id: String,
    val case_id: String? = null,            // medical case it was prescribed under, if any
    val medicine_name: String,
    val dose: String,                       // e.g. "250 mg", "1 tablet"
    val frequency: String,                  // e.g. "Twice daily", "As needed"
    val dose_times: List<String> = emptyList(), // "HH:mm", empty for "As needed"
    val duration_days: Int? = null,         // null = until the vet stops it
    val start_date: String,                 // yyyy-MM-dd
    val end_date: String? = null,           // computed by the database
    val instructions: String? = null,
    val prescribed_by: String? = null,
    val is_active: Boolean = true,
    val stopped_at: String? = null,
    val created_at: String? = null,
    val updated_at: String? = null
)

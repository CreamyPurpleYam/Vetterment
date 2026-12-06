package com.jcm.vetterment.features.data_models

import kotlinx.serialization.Serializable

/** One vaccine dose given to one pet (table: vaccinations). */
@Serializable
data class Vaccination(
    val id: String? = null,
    val pet_id: String,
    val vaccine_name: String,
    val dose_number: Int = 1,
    val date_given: String,                 // yyyy-MM-dd
    val next_due_date: String? = null,      // yyyy-MM-dd, null = final dose / no booster
    val batch_number: String? = null,
    val manufacturer: String? = null,
    val administered_by: String? = null,
    val notes: String? = null,
    val created_at: String? = null,
    val updated_at: String? = null
)

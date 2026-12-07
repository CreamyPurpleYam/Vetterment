package com.jcm.vetterment.features.data_models

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class Appointment(
    val id: String? = null,
    val pet_id: String,
    val owner_id: String,
    val assigned_vet_id: String? = null,
    val appointment_type: String,
    val appointment_date: String,
    val appointment_time: String,
    val reason: String? = null,
    val status: String = "PENDING",
    val notes: String? = null,
    val confirmed_by: String? = null,
    val linked_case_id: String? = null,
    val created_at: String? = null,
    val updated_at: String? = null,
    // Set by the database and the PayPal Edge Functions only; never written by the app.
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val payment_status: String = PAYMENT_NOT_REQUIRED,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val payment_hold_expires_at: String? = null
) {
    val isAwaitingPayment: Boolean
        get() = payment_status == PAYMENT_UNPAID && status == "PENDING"

    /** Milliseconds left in the 15-minute payment hold, or 0 when it has ended. */
    fun paymentHoldRemainingMillis(nowMillis: Long = System.currentTimeMillis()): Long {
        val expires = payment_hold_expires_at?.let { raw ->
            // Supabase may send "2026-12-06 16:20:00+00" (space, no offset minutes).
            val iso = raw.trim().replace(' ', 'T').replace(Regex("([+-]\\d{2})$"), "$1:00")
            runCatching { java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
        } ?: return 0L
        return (expires - nowMillis).coerceAtLeast(0L)
    }

    val scheduledTime: String?
        get() = appointment_time.take(5).takeUnless { it == DATE_ONLY_TIME.take(5) || it.isBlank() }

    val visitDateLabel: String
        get() {
            val day = com.jcm.vetterment.features.components.DisplayFormat.date(appointment_date)
            return scheduledTime?.let { "$day at ${com.jcm.vetterment.features.components.DisplayFormat.time(it)}" } ?: day
        }

    companion object {
        // The existing appointments table requires a time value for every row.
        const val DATE_ONLY_TIME = "00:00:00"

        const val PAYMENT_NOT_REQUIRED = "NOT_REQUIRED"
        const val PAYMENT_UNPAID = "UNPAID"
        const val PAYMENT_PAID = "PAID"
    }
}

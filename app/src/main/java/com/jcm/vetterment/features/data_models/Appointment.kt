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
    val payment_hold_expires_at: String? = null,
    // Missed-visit expiry and rescheduling: set by database functions only.
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val expired_at: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val reschedule_deadline: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val reschedule_count: Int = 0,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val previous_appointment_date: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val cancellation_reason: String? = null,
    // Triage vitals taken at check-in (save_triage_vitals RPC only; 20261208110000).
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val triage_weight_kg: Double? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val triage_temperature_c: Double? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val triage_heart_rate_bpm: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val triage_respiratory_rate: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val triage_chief_complaint: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val triage_recorded_by: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER)
    val triage_recorded_at: String? = null
) {
    /** Vitals were taken at check-in. */
    val hasTriage: Boolean
        get() = triage_recorded_at != null

    /** Checked in with vitals taken, waiting for the vet's examination. */
    val isAwaitingVet: Boolean
        get() = hasTriage && status == "CHECKED_IN"

    /** The triage vitals as a visit form prefill (no findings, diagnosis or plan), or null. */
    fun triageVisitDetails(fallbackDate: String): VisitDetails? = if (!hasTriage) null else VisitDetails(
        visitDate = fallbackDate,
        weightKg = triage_weight_kg,
        temperatureC = triage_temperature_c,
        heartRateBpm = triage_heart_rate_bpm,
        respiratoryRate = triage_respiratory_rate,
        chiefComplaint = triage_chief_complaint
    )

    val isAwaitingPayment: Boolean
        get() = payment_status == PAYMENT_UNPAID && status == "PENDING"

    /** Milliseconds left in the 15-minute payment hold, or 0 when it has ended. */
    fun paymentHoldRemainingMillis(nowMillis: Long = System.currentTimeMillis()): Long {
        val expires = parseTimestamp(payment_hold_expires_at) ?: return 0L
        return (expires - nowMillis).coerceAtLeast(0L)
    }

    /** Missed visit: still PENDING/CONFIRMED at 4:45 PM on its date. Can be rescheduled until [reschedule_deadline]. */
    val isExpired: Boolean
        get() = status == STATUS_EXPIRED

    val isRefundRequested: Boolean
        get() = payment_status == PAYMENT_REFUND_REQUESTED

    val isRefunded: Boolean
        get() = payment_status == PAYMENT_REFUNDED

    /** True when the owner paid the doctor's fee through PayPal (paid, refund pending or refunded). */
    val wasPaidOnline: Boolean
        get() = payment_status in listOf(PAYMENT_PAID, PAYMENT_REFUND_REQUESTED, PAYMENT_REFUNDED)

    /** Reschedule deadline in epoch millis, or null. */
    fun rescheduleDeadlineMillis(): Long? = parseTimestamp(reschedule_deadline)

    /** Whole days (rounded up) left to reschedule; 0 when the deadline passed or is unknown. */
    fun daysLeftToReschedule(nowMillis: Long = System.currentTimeMillis()): Int {
        val deadline = rescheduleDeadlineMillis() ?: return 0
        val left = deadline - nowMillis
        if (left <= 0) return 0
        return ((left + DAY_MILLIS - 1) / DAY_MILLIS).toInt()
    }

    fun canReschedule(nowMillis: Long = System.currentTimeMillis()): Boolean =
        isExpired && (rescheduleDeadlineMillis()?.let { nowMillis <= it } ?: true)

    /** "Dec 15, 2026, 4:45 PM" style deadline label (clinic time), or null. */
    val rescheduleDeadlineLabel: String?
        get() = reschedule_deadline?.let { com.jcm.vetterment.features.components.DisplayFormat.dateTime(it) }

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
        const val PAYMENT_SANDBOX = "SANDBOX"
        const val PAYMENT_REFUND_REQUESTED = "REFUND_REQUESTED"
        const val PAYMENT_REFUNDED = "REFUNDED"

        const val STATUS_EXPIRED = "EXPIRED"

        /** Walk-ins are accepted until 4:45 PM (Asia/Manila); a booking not seen by then expires. */
        const val CLINIC_CUTOFF_LABEL = "4:45 PM"
        const val CLINIC_CUTOFF_HOUR = 16
        const val CLINIC_CUTOFF_MINUTE = 45
        const val RESCHEDULE_WINDOW_DAYS = 7

        private const val DAY_MILLIS = 24L * 60 * 60 * 1000

        /** Supabase may send "2026-12-06 16:20:00+00" (space, no offset minutes). */
        fun parseTimestamp(raw: String?): Long? {
            if (raw.isNullOrBlank()) return null
            val iso = raw.trim().replace(' ', 'T').replace(Regex("([+-]\\d{2})$"), "$1:00")
            return runCatching { java.time.OffsetDateTime.parse(iso).toInstant().toEpochMilli() }.getOrNull()
        }
    }
}

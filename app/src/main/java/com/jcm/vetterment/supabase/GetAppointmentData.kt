package com.jcm.vetterment.supabase

import com.jcm.vetterment.features.data_models.Appointment
import com.jcm.vetterment.features.data_models.Case
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.query.Order
import io.github.jan.supabase.postgrest.rpc
import com.jcm.vetterment.features.data_models.VisitDetails
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.LocalDate

internal fun earliestBookingDate(): LocalDate = LocalDate.parse(clinicDate()).plusDays(1)

internal fun validateBookingDate(date: String): String? {
    val visitDate = runCatching { LocalDate.parse(date.trim()) }.getOrNull()
        ?: return "Choose a valid visit date."
    return if (visitDate < earliestBookingDate()) "Choose tomorrow or a later date." else null
}

/** A reschedule/cancel failure with a message ready to show. */
class AppointmentActionException(val code: String, message: String) : Exception(message)

/** Thrown when the database rejects a booking because the date already has 10 appointments. */
class DailyLimitReachedException : Exception(DAILY_LIMIT_FULL_MESSAGE)

const val DAILY_LIMIT_FULL_MESSAGE = "This day is now full, please pick another date."

/** True when [e] is the daily-limit error raised by the appointments_daily_limit trigger. */
internal fun isDailyLimitError(e: Throwable): Boolean =
    e.message?.contains("DAILY_LIMIT_REACHED") == true

object GetAppointmentData {
    /** Clinic-wide cap on non-cancelled appointments per date. The database enforces it. */
    const val DAILY_BOOKING_LIMIT = 10

    /** The three appointment options available to pet owners. */
    val APPOINTMENT_TYPES = listOf("CONSULTATION", "CONFINEMENT", "SURGERY")

    /** Initial doctor's fee per appointment type (PHP). Final billing is handled at the clinic. */
    fun doctorFee(appointmentType: String?): Int = when (appointmentType?.trim()?.uppercase()) {
        "CONFINEMENT", "SURGERY" -> 700
        else -> 400
    }

    // ─── Create ───────────────────────────────────────────────────────────────

    suspend fun createAppointment(
        appointment: Appointment
    ): Appointment? {
        if (appointment.pet_id.isBlank()) return null
        if (appointment.owner_id.isBlank()) return null
        require(validateBookingDate(appointment.appointment_date) == null) { "Choose tomorrow or a later date." }

        val normalizedType = appointment.appointment_type.trim().uppercase()
        if (normalizedType !in APPOINTMENT_TYPES) return null

        return try {
            SupabaseClient.client
                .from("appointments")
                .insert(appointment.copy(appointment_type = normalizedType)) { select() }
                .decodeSingle<Appointment>()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // The insert may have succeeded even if its response never arrived.
            appointment.id?.let { id ->
                getAppointmentById(id)?.takeIf { it.owner_id == appointment.owner_id }?.let { return it }
            }
            if (isDailyLimitError(e)) throw DailyLimitReachedException()
            e.printStackTrace()
            null
        }
    }

    /** Vet-initiated follow-up checkup from a pet profile. Always a consultation — never a timeline. */
    suspend fun createFollowUpAppointment(
        petId: String,
        ownerId: String,
        date: String,
        time: String,
        reason: String? = null
    ): Appointment? {
        if (petId.isBlank() || ownerId.isBlank()) return null
        if (date.isBlank() || time.isBlank()) return null

        val followUp = Appointment(
            pet_id = petId,
            owner_id = ownerId,
            appointment_type = "CONSULTATION",
            appointment_date = date.trim(),
            appointment_time = "${time.trim()}:00",
            reason = reason?.trim()?.takeIf { it.isNotBlank() },
            notes = "Follow-up checkup scheduled by the clinic."
        )
        return try {
            SupabaseClient.client
                .from("appointments")
                .insert(followUp) { select() }
                .decodeSingle<Appointment>()
        } catch (e: Exception) {
            if (isDailyLimitError(e)) throw DailyLimitReachedException()
            e.printStackTrace()
            null
        }
    }

    // ─── Read ─────────────────────────────────────────────────────────────────

    /**
     * Non-cancelled appointments already booked on [date] (yyyy-MM-dd), clinic-wide.
     * Uses an RPC because pet owners can only read their own appointments.
     * Returns null when the count can't be loaded.
     */
    suspend fun getSlotsTaken(date: String): Int? {
        if (date.isBlank()) return null
        return try {
            SupabaseClient.client.postgrest.rpc(
                "appointment_slots_taken",
                mapOf("p_date" to date.trim())
            ).decodeAs<Int>()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            e.printStackTrace()
            null
        }
    }

    // ─── Missed visits: expiry, reschedule, cancel ────────────────────────────

    /**
     * Moves bookings not seen by 4:45 PM on their date to EXPIRED and cancels
     * expired ones past their 7-day reschedule window (database function
     * expire_overdue_appointments). Safe to call often; errors are ignored so
     * lists still load if the function isn't installed yet.
     */
    suspend fun expireOverdue() {
        try {
            SupabaseClient.client.postgrest.rpc("expire_overdue_appointments")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            android.util.Log.w("GetAppointmentData", "expire_overdue_appointments failed: ${e.message}")
        }
    }

    /**
     * Moves an EXPIRED booking to [newDate] (yyyy-MM-dd). It goes back to
     * PENDING for staff to approve; the PayPal payment carries over.
     * Throws [AppointmentActionException] with a message to show.
     */
    suspend fun rescheduleAppointment(appointmentId: String, newDate: String): Appointment {
        validateBookingDate(newDate)?.let { throw AppointmentActionException("INVALID_DATE", it) }
        return try {
            SupabaseClient.client.postgrest.rpc(
                "reschedule_appointment",
                mapOf("p_appointment_id" to appointmentId, "p_new_date" to newDate.trim())
            ).decodeAs<Appointment>()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            e.printStackTrace()
            throw appointmentActionError(e)
        }
    }

    /**
     * Cancels an EXPIRED booking. A booking paid through PayPal becomes
     * REFUND_REQUESTED for staff to send back.
     */
    suspend fun cancelExpiredAppointment(appointmentId: String): Appointment {
        return try {
            SupabaseClient.client.postgrest.rpc(
                "cancel_expired_appointment",
                mapOf("p_appointment_id" to appointmentId)
            ).decodeAs<Appointment>()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            e.printStackTrace()
            throw appointmentActionError(e)
        }
    }

    private fun appointmentActionError(e: Throwable): AppointmentActionException {
        val text = e.message.orEmpty()
        return when {
            isDailyLimitError(e) -> AppointmentActionException("DAILY_LIMIT_REACHED", DAILY_LIMIT_FULL_MESSAGE)
            "EXPIRED_DEADLINE_PASSED" in text -> AppointmentActionException(
                "EXPIRED_DEADLINE_PASSED", "The 7-day window to reschedule has ended. This booking was cancelled."
            )
            "NOT_EXPIRED" in text -> AppointmentActionException(
                "NOT_EXPIRED", "This booking has already changed. Pull to refresh and check it again."
            )
            "NOT_ALLOWED" in text -> AppointmentActionException("NOT_ALLOWED", "You can't change this booking.")
            "INVALID_DATE" in text -> AppointmentActionException("INVALID_DATE", "Choose tomorrow or a later date.")
            "NOT_FOUND" in text -> AppointmentActionException("NOT_FOUND", "Booking not found.")
            "Could not find the function" in text || "PGRST202" in text -> AppointmentActionException(
                "NOT_INSTALLED", "Rescheduling isn't set up on the server yet."
            )
            else -> AppointmentActionException("SERVER_ERROR", "Couldn't update the booking. Check your connection and try again.")
        }
    }

    suspend fun getAppointmentById(
        appointmentId: String
    ): Appointment? {
        if (appointmentId.isBlank()) return null

        return try {
            SupabaseClient.client
                .from("appointments")
                .select { filter { eq("id", appointmentId) } }
                .decodeSingle<Appointment>()
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    suspend fun getAllAppointments(reportFailure: Boolean = false): List<Appointment> {
        return try {
            SupabaseClient.client
                .from("appointments")
                .select {
                    order("appointment_date", Order.ASCENDING)
                    order("appointment_time", Order.ASCENDING)
                }
                .decodeList<Appointment>()
        } catch (e: Exception) {
            if (reportFailure) throw e
            e.printStackTrace()
            emptyList()
        }
    }

    suspend fun getAppointmentsForOwner(
        ownerId: String,
        reportFailure: Boolean = false
    ): List<Appointment> {
        if (ownerId.isBlank()) return emptyList()

        return try {
            SupabaseClient.client
                .from("appointments")
                .select {
                    filter { eq("owner_id", ownerId) }
                    order("appointment_date", Order.DESCENDING)
                }
                .decodeList<Appointment>()
        } catch (e: Exception) {
            if (reportFailure) throw e
            e.printStackTrace()
            emptyList()
        }
    }

    // ─── Status updates ───────────────────────────────────────────────────────

    /**
     * Confirms an appointment. Treatment is NOT started here — a case is only
     * created when the clinic physically accepts the pet (see [startTreatment]).
     */
    suspend fun confirmAppointment(
        appointmentId: String
    ): Boolean {
        val currentUser =
            SupabaseClient.client.auth.currentUserOrNull() ?: return false

        return try {
            // PostgREST reports 0-row updates as success, so verify the write
            // actually landed before claiming it did.
            val updated = SupabaseClient.client
                .from("appointments").update(mapOf("status" to "CONFIRMED",
                        "confirmed_by" to currentUser.id
                    )
                ) {
                    filter { eq("id", appointmentId) }
                    select()
                }
                .decodeList<Appointment>()
            updated.isNotEmpty()
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    suspend fun cancelAppointment(
        appointmentId: String,
        notes: String? = null
    ): Boolean {
        return try {
            val update = buildMap<String, Any?> {
                put("status", "CANCELLED")
                notes?.trim()?.takeIf { it.isNotBlank() }?.let { put("notes", it) }
            }
            val updated = SupabaseClient.client
                .from("appointments")
                .update(update) {
                    filter { eq("id", appointmentId) }
                    select()
                }
                .decodeList<Appointment>()
            updated.isNotEmpty()
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    suspend fun markNoShow(appointmentId: String): Boolean {
        return try {
            val updated = SupabaseClient.client
                .from("appointments")
                .update(mapOf("status" to "NO_SHOW")) {
                    filter { eq("id", appointmentId) }
                    select()
                }
                .decodeList<Appointment>()
            updated.isNotEmpty()
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /** Marks an appointment as checked in. Treatment itself starts via [startTreatment]. */
    suspend fun checkInAppointment(
        appointmentId: String
    ): Boolean {
        return try {
            val updated = SupabaseClient.client
                .from("appointments")
                .update(mapOf("status" to "CHECKED_IN")) {
                    filter { eq("id", appointmentId) }
                    select()
                }
                .decodeList<Appointment>()
            updated.isNotEmpty()
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /**
     * Completes a visit (consultation follow-through, or post-discharge cleanup).
     * Appointments with linked treatment cases auto-complete at discharge instead.
     */
    suspend fun completeAppointment(
        appointmentId: String
    ): Boolean {
        return try {
            val updated = SupabaseClient.client
                .from("appointments")
                .update(mapOf("status" to "COMPLETED")) {
                    filter { eq("id", appointmentId) }
                    select()
                }
                .decodeList<Appointment>()
            updated.isNotEmpty()
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /**
     * Begins treatment for a confinement/surgery appointment at physical check-in.
     * This is the spec-compliant moment a treatment case is created — never at
     * booking or confirmation. Returns the created case, or null on failure.
     *
     * Idempotent: reuses the case linked to this appointment (or one already
     * created for it) so a retry after a partial failure cannot create a
     * duplicate case.
     */
    suspend fun startTreatment(
        appointmentId: String
    ): Case? {
        val appointment = getAppointmentById(appointmentId) ?: return null

        // Consultations never get a treatment case
        if (appointment.appointment_type !in listOf("CONFINEMENT", "SURGERY")) return null

        // Reuse the existing case if treatment was already started
        appointment.linked_case_id?.let { caseId ->
            return GetCaseData.getCaseById(caseId)
        }

        // A previous run may have created the case but failed to link it.
        // Find it by appointment_id instead of creating a duplicate.
        GetCaseData.getCaseByAppointmentId(appointmentId)?.let { orphan ->
            if (linkCaseToAppointment(appointmentId, orphan.id)) return orphan
        }

        val treatmentCase = GetCaseData.createCase(
            petId = appointment.pet_id,
            caseType = appointment.appointment_type,
            appointmentId = appointmentId
        ) ?: return null

        if (!linkCaseToAppointment(appointmentId, treatmentCase.id)) return null
        return treatmentCase
    }

    /**
     * Links a visit case (a simple, no-timeline case such as a consultation)
     * to its appointment and completes the appointment, since recording the
     * visit closes it. Returns false if either write could not be confirmed.
     */
    suspend fun attachVisitCase(appointmentId: String, caseId: String?): Boolean {
        val linked = linkCaseToAppointment(appointmentId, caseId)
        val appointment = getAppointmentById(appointmentId) ?: return false
        val completed = appointment.status == "COMPLETED" || completeAppointment(appointmentId)
        return linked && completed
    }

    /** Links a treatment case to its appointment. Verified — 0-row updates return false. */
    private suspend fun linkCaseToAppointment(
        appointmentId: String,
        caseId: String?
    ): Boolean {
        if (caseId.isNullOrBlank()) return false
        return try {
            val updated = SupabaseClient.client
                .from("appointments")
                .update(mapOf("linked_case_id" to caseId)) {
                    filter { eq("id", appointmentId) }
                    select()
                }
                .decodeList<Appointment>()
            updated.isNotEmpty()
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    // ─── Triage vitals ────────────────────────────────────────────────────────

    /**
     * Saves triage vitals on a CHECKED_IN appointment (clinical staff, vet or
     * head vet; database function save_triage_vitals). Vitals and chief
     * complaint only — findings, diagnosis and plan stay with the vet.
     * Throws [AppointmentActionException] with a message to show.
     */
    suspend fun saveTriageVitals(appointmentId: String, details: VisitDetails): Appointment {
        return try {
            SupabaseClient.client.postgrest.rpc(
                "save_triage_vitals",
                buildJsonObject {
                    put("p_appointment_id", appointmentId)
                    put("p_weight_kg", details.weightKg)
                    put("p_temperature_c", details.temperatureC)
                    put("p_heart_rate_bpm", details.heartRateBpm)
                    put("p_respiratory_rate", details.respiratoryRate)
                    put("p_chief_complaint", details.chiefComplaint)
                }
            ).decodeAs<Appointment>()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            e.printStackTrace()
            val text = e.message.orEmpty()
            throw when {
                "NOT_CHECKED_IN" in text -> AppointmentActionException("NOT_CHECKED_IN", "Vitals can only be recorded for a checked-in pet.")
                "NOT_ALLOWED" in text -> AppointmentActionException("NOT_ALLOWED", "Only active clinic staff can record vitals.")
                "EMPTY" in text -> AppointmentActionException("EMPTY", "Fill in at least one vital sign or the chief complaint.")
                "Could not find the function" in text || "PGRST202" in text -> AppointmentActionException(
                    "NOT_INSTALLED", "Recording vitals isn't set up on the server yet. Run the triage SQL first."
                )
                else -> AppointmentActionException("SERVER_ERROR", "Unable to confirm the vitals were saved. Check the appointment before retrying.")
            }
        }
    }

    // ─── Linked case ──────────────────────────────────────────────────────────

    suspend fun getLinkedCase(
        appointmentId: String
    ): Case? {
        val appointment = getAppointmentById(appointmentId)
            ?: return null

        val caseId = appointment.linked_case_id
            ?: return null

        return GetCaseData.getCaseById(caseId)
    }
}

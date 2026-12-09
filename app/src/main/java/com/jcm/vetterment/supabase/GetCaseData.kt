package com.jcm.vetterment.supabase

import com.jcm.vetterment.features.data_models.Case
import com.jcm.vetterment.features.data_models.CaseProgress
import com.jcm.vetterment.features.data_models.VisitDetails
import com.jcm.vetterment.features.data_models.Profile
import com.jcm.vetterment.features.data_models.Roles
import com.jcm.vetterment.features.staff.cases.CaseStages
import io.github.jan.supabase.auth.auth
import io.github.jan.supabase.postgrest.from
import io.github.jan.supabase.postgrest.postgrest
import io.github.jan.supabase.postgrest.rpc
import io.github.jan.supabase.postgrest.query.Order
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable

internal fun Case.isActiveMedicalCase(): Boolean =
    current_status !in setOf("COMPLETED", "CANCELLED") &&
        (current_status != "DISCHARGED" || actual_discharge_date.isNullOrBlank())

internal fun Case.medicalCaseStatusLabel(): String =
    if (current_status == "DISCHARGED" && !actual_discharge_date.isNullOrBlank()) "Discharged"
    else CaseStages.displayName(current_status)

/**
 * Case lock (mirrors guard_case_lock in 20261208110000): an unclaimed case is
 * open to any active vet; a claimed one only to its claiming vet or the head vet.
 */
internal fun Case.canBeChangedBy(profile: Profile?): Boolean =
    profile != null && profile.deactivated_at == null && Roles.isVetLevel(profile.role) &&
        (assigned_vet_id == null || assigned_vet_id == profile.id || profile.role == Roles.HEAD_VET)

internal class ActiveMedicalCaseException(val cases: List<Case>) : IllegalStateException(
    "This patient already has an active medical case."
)

object GetCaseData {
    suspend fun getActiveCasesForPet(petId: String): List<Case> =
        getCasesForPet(petId, reportFailure = true).filter { it.isActiveMedicalCase() }
    // ─── Create ─────────────────────────────────────────────────────────────

    suspend fun createCase(
        petId: String,
        caseType: String,
        appointmentId: String? = null,
        requestId: String? = null
    ): Case? {
        if (petId.isBlank()) return null

        val normalizedType = caseType.trim().uppercase()
        if (normalizedType !in CaseStages.CREATABLE_CASE_TYPES) return null

        val currentUser =
            SupabaseClient.client.auth.currentUserOrNull() ?: return null

        val initialStatus = CaseStages.stagesFor(normalizedType).first()

        val newCase = Case(
            id = requestId,
            pet_id = petId,
            case_type = normalizedType,
            current_status = initialStatus,
            appointment_id = appointmentId,
            created_by = currentUser.id
        )

        return try {
            val active = getActiveCasesForPet(petId)
            if (active.isNotEmpty()) {
                active.firstOrNull { (requestId != null && it.id == requestId || appointmentId != null) &&
                    it.case_type == normalizedType && it.appointment_id == appointmentId }?.let { return it }
                throw ActiveMedicalCaseException(active)
            }
            val created = SupabaseClient.client
                .from("cases")
                .insert(newCase) { select() }
                .decodeSingle<Case>()

            // Insert the first progress entry. The case row itself is verified
            // above, so on progress failure return the case (a null would
            // invite a duplicate-case retry) and log the gap.
            val caseId = created.id
            if (caseId != null &&
                !insertProgressWithRetry(
                    caseId = caseId,
                    status = initialStatus,
                    notes = "Case opened.",
                    recordedBy = currentUser.id
                )
            ) {
                System.err.println("Case $caseId created but its initial progress entry could not be saved")
            }

            created

        } catch (e: Exception) {
            if (e is CancellationException || e is ActiveMedicalCaseException) throw e
            val recovered = requestId?.let { getCaseById(it) }?.takeIf {
                it.pet_id == petId && it.case_type == normalizedType && it.appointment_id == appointmentId
            }
            if (recovered != null) return recovered
            val active = try {
                getActiveCasesForPet(petId)
            } catch (lookupError: Exception) {
                if (lookupError is CancellationException) throw lookupError
                emptyList()
            }
            active.firstOrNull { appointmentId != null && it.appointment_id == appointmentId &&
                it.case_type == normalizedType }?.let { return it }
            if (active.isNotEmpty() || e.message.orEmpty().contains("Patient already has an active medical case", ignoreCase = true)) {
                throw ActiveMedicalCaseException(active)
            }
            e.printStackTrace()
            null
        }
    }

    // ─── Read ────────────────────────────────────────────────────────────────

    suspend fun getCaseById(
        caseId: String
    ): Case? {
        if (caseId.isBlank()) return null

        return try {
            SupabaseClient.client
                .from("cases")
                .select {
                    filter { eq("id", caseId) }
                }
                .decodeSingle<Case>()
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    suspend fun getCaseByAppointmentId(
        appointmentId: String
    ): Case? {
        if (appointmentId.isBlank()) return null

        return try {
            SupabaseClient.client
                .from("cases")
                .select {
                    filter { eq("appointment_id", appointmentId) }
                    limit(1)
                }
                .decodeList<Case>()
                .firstOrNull()
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    suspend fun getCasesForPet(
        petId: String,
        reportFailure: Boolean = false
    ): List<Case> {
        if (petId.isBlank()) return emptyList()

        return try {
            SupabaseClient.client
                .from("cases")
                .select {
                    filter { eq("pet_id", petId) }
                    order("created_at", Order.DESCENDING)
                }
                .decodeList<Case>()
        } catch (e: Exception) {
            if (reportFailure) throw e
            e.printStackTrace()
            emptyList()
        }
    }

    suspend fun getAllCases(): List<Case> {
        return try {
            SupabaseClient.client
                .from("cases")
                .select {
                    order("updated_at", Order.DESCENDING)
                }
                .decodeList<Case>()
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    suspend fun getProgressForCase(
        caseId: String
    ): List<CaseProgress> {
        if (caseId.isBlank()) return emptyList()

        return try {
            SupabaseClient.client
                .from("case_progress")
                .select {
                    filter { eq("case_id", caseId) }
                    order("recorded_at", Order.ASCENDING)
                }
                .decodeList<CaseProgress>()
        } catch (e: Exception) {
            e.printStackTrace()
            emptyList()
        }
    }

    // ─── Update ──────────────────────────────────────────────────────────────

    data class CaseAdvanceResult(val case: Case, val warning: String?)

    suspend fun advanceCaseStatus(
        caseId: String,
        notes: String = ""
    ): CaseAdvanceResult? {
        val currentCase = getCaseById(caseId) ?: return null
        val stages = CaseStages.stagesFor(currentCase.case_type, currentCase.current_status)
        val currentIndex = stages.indexOf(currentCase.current_status)

        if (currentCase.assigned_vet_id == null) { return null }
        // Already at final stage
        if (currentIndex == -1 || currentIndex >= stages.lastIndex) return null

        val nextStatus = stages[currentIndex + 1]
        val currentUser =
            SupabaseClient.client.auth.currentUserOrNull() ?: return null

        return try {
            // PostgREST reports 0-row updates as success, so verify the
            // status change actually landed before recording it.
            val updatedRows = SupabaseClient.client
                .from("cases")
                .update(mapOf("current_status" to nextStatus)) {
                    filter { eq("id", caseId) }
                    select()
                }
                .decodeList<Case>()
            val updated = updatedRows.firstOrNull() ?: return null
            val warnings = mutableListOf<String>()

            if (!insertProgressWithRetry(
                    caseId = caseId,
                    status = nextStatus,
                    notes = notes.trim().takeIf { it.isNotBlank() },
                    recordedBy = currentUser.id
                )
            ) {
                warnings += "Status updated, but the progress note could not be confirmed."
            }

            // Discharge completes the linked appointment (treatment finished)
            if (nextStatus == "DISCHARGED") {
                currentCase.appointment_id?.let { appointmentId ->
                    try {
                        if (!GetAppointmentData.completeAppointment(appointmentId)) {
                            // One retry before giving up and logging the gap
                            if (!GetAppointmentData.completeAppointment(appointmentId)) {
                                warnings += "Status updated, but the linked appointment could not be completed."
                            }
                        }
                    } catch (e: Exception) {
                        warnings += "Status updated, but the linked appointment could not be completed."
                    }
                }
            }

            CaseAdvanceResult(updated, warnings.joinToString(" ").takeIf { it.isNotBlank() })

        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    suspend fun updateCaseDetails(
        caseId: String,
        diagnosis: String? = null,
        treatmentPlan: String? = null,
        medicationInstructions: String? = null,
        notes: String? = null,
        dischargeSummary: String? = null,
        admissionDate: String? = null,
        expectedDischargeDate: String? = null,
        actualDischargeDate: String? = null
    ): Boolean {
        if (caseId.isBlank()) return false

        val updates = buildMap<String, Any?> {
            diagnosis?.let { put("diagnosis", it.trim().takeIf { v -> v.isNotBlank() }) }
            treatmentPlan?.let { put("treatment_plan", it.trim().takeIf { v -> v.isNotBlank() }) }
            medicationInstructions?.let { put("medication_instructions", it.trim().takeIf { v -> v.isNotBlank() }) }
            notes?.let { put("notes", it.trim().takeIf { v -> v.isNotBlank() }) }
            dischargeSummary?.let { put("discharge_summary", it.trim().takeIf { v -> v.isNotBlank() }) }
            admissionDate?.let { put("admission_date", it.trim().takeIf { v -> v.isNotBlank() }) }
            expectedDischargeDate?.let { put("expected_discharge_date", it.trim().takeIf { v -> v.isNotBlank() }) }
            actualDischargeDate?.let { put("actual_discharge_date", it.trim().takeIf { v -> v.isNotBlank() }) }
        }

        if (updates.isEmpty()) return false

        return try {
            val updatedRows = SupabaseClient.client
                .from("cases")
                .update(updates) {
                    filter { eq("id", caseId) }
                    select()
                }
                .decodeList<Case>()
            updatedRows.isNotEmpty()
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    suspend fun claimCase(caseId: String): Case? {
        val user = SupabaseClient.client.auth.currentUserOrNull()
            ?: return null

        return try {
            // Update with select() and decode the returned rows: an
            // RLS-blocked or stale claim affects 0 rows and must not be
            // reported as success.
            SupabaseClient.client
                .from("cases")
                .update(
                    mapOf("assigned_vet_id" to user.id)
                ) {
                    filter { eq("id", caseId) }
                    select()
                }
                .decodeList<Case>()
                .firstOrNull()

        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    /**
     * Head vet only: moves a case to another active vet (database function
     * reassign_case), which also logs the change in the case's progress.
     * Throws with a message ready to show.
     */
    suspend fun reassignCase(caseId: String, vetId: String): Case {
        return try {
            SupabaseClient.client.postgrest.rpc(
                "reassign_case",
                mapOf("p_case_id" to caseId, "p_vet_id" to vetId)
            ).decodeAs<Case>()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            val text = e.message.orEmpty()
            throw IllegalStateException(when {
                "NOT_ALLOWED" in text -> "Only the head veterinarian can reassign a case."
                "CASE_CLOSED" in text -> "This case is already closed."
                "SAME_VET" in text -> "The case is already assigned to this veterinarian."
                "INVALID_VET" in text -> "Choose an active veterinarian."
                "Could not find the function" in text || "PGRST202" in text ->
                    "Reassigning isn't set up on the server yet. Run the case lock SQL first."
                else -> "Unable to confirm the reassignment. Check the case before retrying."
            })
        }
    }

    // ─── Visit records ───────────────────────────────────────────────────────
    // Every visit is a case. Confinement and Surgery cases keep their timeline;
    // any other visit (e.g. a consultation) is a simple case saved already
    // COMPLETED: no timeline, no claiming, never "active care", and it never
    // blocks creating another case. Vet / head vet only (enforced in SQL).

    /** Thrown on save when the visit-details columns don't exist yet. */
    class VisitDetailsNotSetUpException : Exception(
        "Visit records aren't set up on the server yet. Run the case visit details SQL in Supabase first."
    )

    @Serializable
    private data class VisitCaseInsert(
        val pet_id: String,
        val case_type: String,
        val current_status: String,
        val appointment_id: String? = null,
        val assigned_vet_id: String,
        val created_by: String,
        val admission_date: String,
        val weight_kg: Double? = null,
        val temperature_c: Double? = null,
        val heart_rate_bpm: Int? = null,
        val respiratory_rate: Int? = null,
        val chief_complaint: String? = null,
        val exam_findings: String? = null,
        val diagnosis: String? = null,
        val treatment_plan: String? = null
    )

    /**
     * Records a visit as a simple, already-completed case (no timeline).
     * The signed-in vet is the attending vet. Returns the saved case, or null
     * when the insert did not land.
     */
    suspend fun recordVisitCase(
        petId: String,
        caseType: String,
        details: VisitDetails,
        appointmentId: String? = null
    ): Case? {
        if (petId.isBlank()) return null
        val normalizedType = caseType.trim().uppercase()
        // Timeline cases are opened through check-in / Create Medical Case instead.
        if (CaseStages.hasTimeline(normalizedType)) return null
        val currentUser = SupabaseClient.client.auth.currentUserOrNull() ?: return null
        return visitWrite {
            SupabaseClient.client.from("cases").insert(
                VisitCaseInsert(
                    pet_id = petId,
                    case_type = normalizedType,
                    current_status = "COMPLETED",
                    appointment_id = appointmentId,
                    assigned_vet_id = currentUser.id,
                    created_by = currentUser.id,
                    admission_date = details.visitDate,
                    weight_kg = details.weightKg,
                    temperature_c = details.temperatureC,
                    heart_rate_bpm = details.heartRateBpm,
                    respiratory_rate = details.respiratoryRate,
                    chief_complaint = details.chiefComplaint,
                    exam_findings = details.examFindings,
                    diagnosis = details.diagnosis,
                    treatment_plan = details.plan
                )
            ) { select() }.decodeSingle<Case>()
        }
    }

    /**
     * Saves visit details on an existing case (any type). The visit date is
     * written as admission_date only for simple visit cases, so a timeline
     * case keeps its own admission date. Verified: a 0-row update returns null.
     */
    suspend fun updateVisitDetails(case: Case, details: VisitDetails): Case? {
        val caseId = case.id ?: return null
        val updates = buildMap<String, Any?> {
            put("weight_kg", details.weightKg)
            put("temperature_c", details.temperatureC)
            put("heart_rate_bpm", details.heartRateBpm)
            put("respiratory_rate", details.respiratoryRate)
            put("chief_complaint", details.chiefComplaint)
            put("exam_findings", details.examFindings)
            put("diagnosis", details.diagnosis)
            put("treatment_plan", details.plan)
            if (!CaseStages.hasTimeline(case.case_type)) put("admission_date", details.visitDate)
        }
        return visitWrite {
            SupabaseClient.client.from("cases").update(updates) {
                filter { eq("id", caseId) }
                select()
            }.decodeList<Case>().firstOrNull()
        }
    }

    private suspend fun <T> visitWrite(block: suspend () -> T?): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            e.printStackTrace()
            val message = e.message.orEmpty()
            // PGRST204: a visit column is missing because the SQL hasn't been run.
            if (message.contains("PGRST204") ||
                (message.contains("column", ignoreCase = true) &&
                    listOf("weight_kg", "temperature_c", "chief_complaint", "exam_findings").any { message.contains(it) })
            ) throw VisitDetailsNotSetUpException()
            null
        }

    // ─── Private helpers ─────────────────────────────────────────────────────

    private suspend fun insertProgress(
        caseId: String,
        status: String,
        notes: String? = null,
        recordedBy: String
    ): Boolean {
        return try {
            val progress = CaseProgress(
                case_id = caseId,
                status = status,
                notes = notes,
                recorded_by = recordedBy
            )
            SupabaseClient.client
                .from("case_progress")
                .insert(progress)
            true
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    /** Inserts a progress entry, retrying once before giving up. */
    private suspend fun insertProgressWithRetry(
        caseId: String,
        status: String,
        notes: String? = null,
        recordedBy: String
    ): Boolean {
        if (insertProgress(caseId, status, notes, recordedBy)) return true
        return insertProgress(caseId, status, notes, recordedBy)
    }
}
